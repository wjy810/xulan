package cn.xulan.org;

import static cn.xulan.core.Failure.*;

import cn.xulan.core.Actions;
import cn.xulan.core.Actor;
import cn.xulan.core.Db;
import cn.xulan.core.Row;
import cn.xulan.delivery.Eligibility;
import cn.xulan.identity.Sessions;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * A03 成员批量导入（支持 UTF-8 CSV 与 XLSX 首个工作表）：预检不落库，任一错误阻止整表提交，确认整批幂等。
 */
@Service
public class MemberImportService {
    private static final int MAX_ROWS = 1000;
    private static final Duration ACTIVATION_TTL = Duration.ofDays(7);

    private final Db db;
    private final Actions actions;
    private final Directory directory;
    private final CatalogCache cache;
    private final Eligibility eligibility;

    public MemberImportService(
            Db db,
            Actions actions,
            Directory directory,
            CatalogCache cache,
            Eligibility eligibility) {
        this.db = db;
        this.actions = actions;
        this.directory = directory;
        this.cache = cache;
        this.eligibility = eligibility;
    }

    public Row columns(Actor a,MultipartFile file) {
        a.require("org");
        check(file!=null&&!file.isEmpty(),"请上传非空的 CSV 或 XLSX 文件");
        var sheet=MemberColumns.inspect();
        parseFile(file,sheet);
        return sheet.describe(MemberColumns.hash(file));
    }

    public Row preview(Actor a, MultipartFile file, String modeRaw,String mapping,String selected,String sourceHash) {
        a.require("org");
        check(file != null && !file.isEmpty(), "请上传非空的 CSV 或 XLSX 文件");
        String mode = required(modeRaw == null ? "CREATE" : modeRaw, 10, "导入模式").toUpperCase(Locale.ROOT);
        check("CREATE".equals(mode) || "UPDATE".equals(mode), "导入模式仅支持 CREATE 或 UPDATE");

        var layout=MemberColumns.create(db,mode,mapping,selected);
        String hash=MemberColumns.hash(file);
        if(mapping!=null&&!mapping.isBlank()&&!hash.equals(sourceHash))
            throw conflict("STALE_SNAPSHOT","已选择的文件内容发生变化，请重新核对表头");
        List<ParsedLine> parsed = parseFile(file,layout);
        check(!parsed.isEmpty(), "导入文件中未读取到数据行");
        check(parsed.size() <= MAX_ROWS, "单次导入最多支持 " + MAX_ROWS + " 行，请分批处理");

        long t = a.tenant();
        long catalogVersion = cache.catalogVersion(t);

        Map<String, Row> deptByCode = indexActiveDict(t, "departments", catalogVersion);
        Map<String, Row> jobByCode = indexActiveDict(t, "jobs", catalogVersion);
        Map<String, Row> regionByCode = indexActiveDict(t, "regions", catalogVersion);
        Map<String, Row> langByCode = indexActiveDict(t, "languages", catalogVersion);
        Map<String, Row> deviceByCode = indexActiveDict(t, "devices", catalogVersion);

        // 读取当前企业全部成员以做工号查重、无变化比对与主管环路检测
        Map<String, Row> existingByNo = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<Long, String> existingNoById = new HashMap<>();
        Map<Long, List<Long>> existingDevicesByMember = new HashMap<>();
        for (Row m :
                db.all(
                        """
                        SELECT id,employee_no,name,department_id,job_id,region_id,language,manager_id,status,employed,version
                        FROM member WHERE tenant_id=?
                        """,
                        t)) {
            existingByNo.put(m.s("employeeNo"), m);
            existingNoById.put(m.id(), m.s("employeeNo"));
        }
        for (Row sd : db.all("SELECT member_id,device_id FROM service_device WHERE tenant_id=?", t)) {
            existingDevicesByMember.computeIfAbsent(sd.n("memberId"), k -> new ArrayList<>()).add(sd.n("deviceId"));
        }

        // 1. 统计文件内重复工号（标出全部重复行）
        Map<String, Integer> noCounts = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (ParsedLine line : parsed) {
            if (!line.employeeNo.isEmpty()) {
                noCounts.merge(line.employeeNo, 1, Integer::sum);
            }
        }

        List<ValidatedLine> validated = new ArrayList<>(parsed.size());
        Set<String> validBatchEmployeeNos = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (ParsedLine line : parsed) {
            ValidatedLine v =
                    validateSingleRow(
                            a,
                            mode,
                            line,
                            noCounts,
                            deptByCode,
                            jobByCode,
                            regionByCode,
                            langByCode,
                            deviceByCode,
                            existingByNo,
                            existingNoById,
                            existingDevicesByMember);
            Row original=existingByNo.get(v.employeeNo);
            if("UPDATE".equals(v.result)){
                v.changes=changes(v,original,existingDevicesByMember.getOrDefault(original.id(),List.of()),
                        existingNoById,deptByCode,jobByCode,regionByCode,deviceByCode);
            }
            validated.add(v);
            if (!"ERROR".equals(v.result) && !v.employeeNo.isEmpty()) {
                validBatchEmployeeNos.add(v.employeeNo);
            }
        }

        // 2. 校验主管存在性与循环主管链（覆盖 AT-05）
        checkManagersAndCycles(validated, existingByNo, existingNoById, validBatchEmployeeNos);

        boolean allValid = validated.stream().noneMatch(v -> "ERROR".equals(v.result));
        List<Row> persistRows = new ArrayList<>(validated.size());
        List<Row> responseRows = new ArrayList<>(validated.size());
        var people=new LinkedHashMap<Long,Row>();
        for (ValidatedLine v:validated) if("UPDATE".equals(v.result)) {
            Row original=existingByNo.get(v.employeeNo);
            var devices=v.hasDevices?v.deviceIds:existingDevicesByMember.getOrDefault(original.id(),List.of());
            String services=devices.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
            people.put(original.id(),profile(v.toPersistRow().with("memberId",original.id(),"baseVersion",original.n("version"),
                    "status",original.s("status"),"serviceIds",services)));
        }
        var impacts=directory.reviewImports(a,people);
        for (ValidatedLine v : validated) {
            Row existing = existingByNo.get(v.employeeNo);
            Row stored=v.toPersistRow().with("baseVersion",existing==null?null:existing.n("version"));
            if("UPDATE".equals(v.result)) {
                var impact=impacts.get(existing.id());
                stored.with("memberId",existing.id(),"status",existing.s("status"),
                        "serviceIds",people.get(existing.id()).s("serviceIds"),"impactHash",impact.s("impactHash"));
                v.changes.add("保留角色 "+impact.s("roles")+"、直接共享 "+impact.n("shares")+" 项，待审批 "+impact.n("approvals")+" 项");
                v.changes.add("有效授权 "+impact.n("grants")+" 项，其中未签 "+impact.n("unsigned")+
                        " 项，将撤回 "+impact.n("revoked")+" 项，另有 "+impact.n("pendingChanges")+" 项未发义务受影响");
                stored.with("changes",v.changes);
            }
            persistRows.add(stored);
            responseRows.add(
                    Row.of(
                            "line", v.line,
                            "employeeNo", v.employeeNo,
                            "name", v.name,
                            "result", v.result,
                            "message", v.message,"changes",v.changes));
        }

        long jobId =
                db.insert(
                        """
                        INSERT INTO import_job(tenant_id,member_id,mode,catalog_version,rows_json,valid,created_at,source_hash,column_map,update_fields)
                        VALUES(?,?,?,?,?,?,?,?,?,?)
                        """,
                        t,
                        a.id(),
                        mode,
                        catalogVersion,
                        db.json(persistRows),
                        allValid,
                        db.now(),hash,db.json(layout.mapping),db.json(layout.updateFields));
        return Row.of("id", jobId, "rows", responseRows, "valid", allValid,"sourceHash",hash,"updateFields",layout.updateFields);
    }

    public byte[] errors(Actor a,long jobId) {
        a.require("org");
        Row job=db.one("SELECT rows_json,valid FROM import_job WHERE tenant_id=? AND member_id=? AND id=?",
                a.tenant(),a.id(),jobId);
        check(!job.yes("valid"),"本次预检没有错误行");
        var output=new StringBuilder("\uFEFF").append(cn.xulan.core.Csv.line("原表行号","工号","校验问题"));
        int count=0;
        for(Row row:db.rows(job.s("rowsJson"))) {
            if(!row.is("result","ERROR"))continue;
            output.append(cn.xulan.core.Csv.line(row.n("line"),row.s("employeeNo"),row.s("message")));
            count++;
        }
        actions.log(a,"IMPORT",jobId,"下载导入错误行",count+" 条校验问题",null);
        return output.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Row profile(Row row) {
        return Row.id(row.n("memberId")).with("departmentId",row.n("departmentId"),"jobId",row.n("jobId"),
                "regionId",row.nullable("regionId"),"language",row.s("language"),"status",row.s("status"),
                "employed",true,"version",row.n("baseVersion"),"serviceIds",row.s("serviceIds"));
    }

    private void verifyImpact(Actor a,List<Row> rows) {
        var people=new LinkedHashMap<Long,Row>();
        for(Row row:rows) if(row.is("result","UPDATE")) {
            if(row.get("impactHash")==null)throw stale();
            people.put(row.n("memberId"),profile(row));
        }
        if(people.isEmpty())return;
        var args=new ArrayList<Object>(List.of(a.tenant()));
        args.addAll(people.keySet());
        var locked=db.all("SELECT id,department_id,version FROM member WHERE tenant_id=? AND id IN "+
                Db.marks(people.keySet())+" ORDER BY id FOR UPDATE",args.toArray());
        if(locked.size()!=people.size())throw stale();
        for(var person:locked){
            a.require("org",person.n("departmentId"));
            if(people.get(person.id()).n("version")!=person.n("version")) throw stale();
        }
        var impacts=directory.reviewImports(a,people);
        for(Row row:rows) if(row.is("result","UPDATE") &&
                !impacts.get(row.n("memberId")).is("impactHash",row.s("impactHash")))throw stale();
    }

    public Row commit(Actor a, long jobId) {
        a.require("org");
        return actions.run(
                a,
                "import_commit:" + jobId,
                Row.id(jobId),
                () -> {
                    long t = a.tenant();
                    Row job =
                            db.one(
                                    """
                                    SELECT id,member_id,mode,catalog_version,rows_json,valid,committed_at,update_fields
                                    FROM import_job WHERE tenant_id=? AND id=? FOR UPDATE
                                    """,
                                    t,
                                    jobId);
                    cn.xulan.core.Failure.allow(job.n("memberId")==a.id());
                    check(job.yes("valid"), "预检包含错误行，已阻止整表提交");
                    if (job.get("committedAt") != null) {
                        throw conflict("ALREADY_COMMITTED", "该导入预检已完成提交，请勿重复写入");
                    }
                    if(job.is("mode","UPDATE") && (job.get("updateFields")==null||db.strings(job.s("updateFields")).isEmpty()))throw stale();
                    long currentCatalog = db.one("SELECT catalog_version FROM tenant WHERE id=? FOR UPDATE",t).n("catalogVersion");
                    if (currentCatalog != job.n("catalogVersion")) {
                        throw stale();
                    }

                    String tz = db.one("SELECT timezone FROM tenant WHERE id=?", t).s("timezone");
                    List<Row> rows = db.rows(job.s("rowsJson"));
                    verifyImpact(a,rows);
                    Map<String, Long> createdOrUpdatedIds = new LinkedHashMap<>();
                    List<Row> pendingManagerBindings = new ArrayList<>();
                    int createdCount = 0;
                    int updatedCount = 0;
                    int sameCount = 0;

                    for (Row row : rows) {
                        String result = row.s("result");
                        if (row.get("baseVersion")!=null) {
                            Row current=db.find("SELECT version,department_id FROM member WHERE tenant_id=? AND employee_no=? FOR UPDATE",t,row.s("employeeNo"));
                            if (current==null || current.n("version")!=row.n("baseVersion")) throw stale();
                            a.require("org",current.n("departmentId"));
                        }
                        if ("SAME".equals(result)) {
                            sameCount++;
                            continue;
                        }
                        String empNo = row.s("employeeNo");
                        String name = row.s("name");
                        long deptId = row.n("departmentId");
                        long jobDictId = row.n("jobId");
                        a.require("org", deptId);
                        Long regionId = row.nullable("regionId");
                        String language = row.get("language") == null ? null : row.s("language");
                        List<Long> deviceIds = parseLongList(row.get("deviceIds"));
                        boolean hasDeviceCol = row.yes("hasDevices");

                        if ("NEW".equals(result)) {
                            String token = Sessions.token();
                            long newId =
                                    db.insert(
                                            """
                                            INSERT INTO member(tenant_id,employee_no,name,department_id,job_id,region_id,language,
                                                status,employed,timezone,activation_hash,activation_expiry,version)
                                            VALUES(?,?,?,?,?,?,?,'PENDING',1,?,?,?,1)
                                            """,
                                            t,
                                            empNo,
                                            name,
                                            deptId,
                                            jobDictId,
                                            regionId,
                                            language,
                                            tz,
                                            Db.digest(token),
                                            db.now().plus(ACTIVATION_TTL));
                            if (!deviceIds.isEmpty()) {
                                directory.replaceMemberDevices(t, newId, deviceIds);
                            }
                            db.update(
                                    """
                                    INSERT INTO role_grant(tenant_id,member_id,role_id,scope_id)
                                    SELECT tenant_id,?,id,0 FROM app_role WHERE tenant_id=? AND code='EMPLOYEE'
                                    ON DUPLICATE KEY UPDATE scope_id=scope_id
                                    """,
                                    newId,
                                    t);
                            directory.recordMemberChange(t, newId, "批量导入新增成员：" + name + "（" + empNo + "）");
                            createdOrUpdatedIds.put(empNo, newId);
                            createdCount++;
                        } else if ("UPDATE".equals(result)) {
                            Row existing =
                                    db.one(
                                            "SELECT id,department_id,employed FROM member WHERE tenant_id=? AND employee_no=? FOR UPDATE",
                                            t,
                                            empNo);
                            a.require("org", existing.n("departmentId"));
                            check(existing.yes("employed"), "离职成员不能通过导入更新：" + empNo);
                            long mid = existing.id();
                            db.update(
                                    """
                                    UPDATE member SET name=?,department_id=?,job_id=?,region_id=?,language=?,version=version+1
                                    WHERE tenant_id=? AND id=?
                                    """,
                                    name,
                                    deptId,
                                    jobDictId,
                                    regionId,
                                    language,
                                    t,
                                    mid);
                            if (hasDeviceCol) {
                                directory.replaceMemberDevices(t, mid, deviceIds);
                            }
                            directory.recordMemberChange(t, mid, "批量导入更新成员属性：" + name + "（" + empNo + "）");
                            eligibility.recheck(a, mid, "批量导入更新成员属性");
                            String changes=row.s("changes");
                            String summary=changes.length()<=1400?changes:changes.substring(0,1400)+"…";
                            actions.log(a,"MEMBER",mid,"批量调整成员","导入 "+jobId+" · "+summary,"按已确认导入预检变更");
                            createdOrUpdatedIds.put(empNo, mid);
                            updatedCount++;
                        }
                        if (row.get("managerNo") != null && !row.s("managerNo").isBlank()) {
                            pendingManagerBindings.add(Row.of("employeeNo", empNo, "managerNo", row.s("managerNo")));
                        }
                    }

                    // 第二趟写入直属主管外键（支持同批新员工互指主管）
                    for (Row bind : pendingManagerBindings) {
                        Long memberId = createdOrUpdatedIds.get(bind.s("employeeNo"));
                        if (memberId == null) continue;
                        Long managerId = createdOrUpdatedIds.get(bind.s("managerNo"));
                        if (managerId == null) {
                            Row mgr =
                                    db.find(
                                            "SELECT id FROM member WHERE tenant_id=? AND employee_no=? AND employed=1",
                                            t,
                                            bind.s("managerNo"));
                            check(mgr != null, "主管工号不可用：" + bind.s("managerNo"));
                            managerId = mgr.id();
                        }
                        db.update(
                                "UPDATE member SET manager_id=? WHERE tenant_id=? AND id=?",
                                managerId,
                                t,
                                memberId);
                    }

                    if(!pendingManagerBindings.isEmpty())checkCommittedManagers(t,createdOrUpdatedIds.values());
                    db.update("UPDATE import_job SET committed_at=? WHERE tenant_id=? AND id=?", db.now(), t, jobId);
                    actions.log(
                            a,
                            "IMPORT",
                            jobId,
                            "批量导入成员",
                            "新增 " + createdCount + " · 更新 " + updatedCount + " · 无变化 " + sameCount,
                            null);
                    return Row.of("id", jobId, "created", createdCount, "updated", updatedCount, "same", sameCount);
                });
    }

    private static String code(Map<String,Row> dict,Long id) {
        if(id==null||id==0)return "未登记";
        return dict.values().stream().filter(d->d.id()==id).findFirst().map(d->d.s("code")).orElse("#"+id);
    }
    private static List<String> changes(ValidatedLine next,Row old,List<Long> devices, Map<Long,String> numbers,
                                        Map<String,Row> departments,Map<String,Row> jobs,Map<String,Row> regions,
                                        Map<String,Row> deviceCodes) {
        var result=new ArrayList<String>();
        if(!next.name.equals(old.s("name")))result.add("姓名 "+old.s("name")+" → "+next.name);
        if(next.departmentId!=old.n("departmentId"))result.add("部门 "+code(departments,old.nullable("departmentId"))+" → "+code(departments,next.departmentId));
        if(next.jobId!=old.n("jobId"))result.add("岗位 "+code(jobs,old.nullable("jobId"))+" → "+code(jobs,next.jobId));
        if(!Objects.equals(next.regionId,old.nullable("regionId")))result.add("地区 "+code(regions,old.nullable("regionId"))+" → "+code(regions,next.regionId));
        if(!Objects.equals(next.language,blankToNull(old.s("language"))))result.add("工作语言 "+(old.s("language").isBlank()?"未登记":old.s("language"))+" → "+next.language);
        if(!next.managerNo.isBlank()&&!next.managerNo.equalsIgnoreCase(numbers.get(old.n("managerId"))))result.add("主管 → "+next.managerNo);
        if(next.hasDevices){
            var newOnes=next.deviceIds.stream().filter(id->!devices.contains(id)).map(id->code(deviceCodes,id)).toList();
            var same=devices.stream().filter(next.deviceIds::contains).map(id->code(deviceCodes,id)).toList();
            var removed=devices.stream().filter(id->!next.deviceIds.contains(id)).map(id->code(deviceCodes,id)).toList();
            if(!newOnes.isEmpty())result.add("新增机型 "+String.join("、",newOnes));
            if(!same.isEmpty())result.add("保留机型 "+String.join("、",same));
            if(!removed.isEmpty())result.add("移除机型 "+String.join("、",removed));
        }
        return result;
    }
    private void checkCommittedManagers(long tenant,java.util.Collection<Long> affected) {
        // The manager of an unchanged employee might have changed after preflight.
        var parents=new HashMap<Long,Long>();
        for(Row person:db.all("SELECT id,manager_id FROM member WHERE tenant_id=? AND employed=1 FOR UPDATE",tenant)){
            parents.put(person.id(),person.nullable("managerId"));
        }
        for(Long edited:affected) {
            var seen=new HashSet<Long>();
            Long current=edited;
            while(current!=null) {
                if(!seen.add(current))throw conflict("STALE_SNAPSHOT","主管关系已变化且形成循环，请重新预检");
                current=parents.get(current);
            }
        }
    }

    private ValidatedLine validateSingleRow(
            Actor a,
            String mode,
            ParsedLine line,
            Map<String, Integer> noCounts,
            Map<String, Row> deptByCode,
            Map<String, Row> jobByCode,
            Map<String, Row> regionByCode,
            Map<String, Row> langByCode,
            Map<String, Row> deviceByCode,
            Map<String, Row> existingByNo,
            Map<Long, String> existingNoById,
            Map<Long, List<Long>> existingDevicesByMember) {
        List<String> errors = new ArrayList<>();
        if (line.employeeNo.isEmpty()) errors.add("缺少工号");
        else if (line.employeeNo.length() > 50) errors.add("工号超过 50 字符");
        else if (noCounts.getOrDefault(line.employeeNo, 0) > 1) errors.add("文件内存在重复工号");

        Row existing=existingByNo.get(line.employeeNo);
        if ("UPDATE".equals(mode)) {
            if(existing==null||!a.can("org",existing.n("departmentId"))){
                return new ValidatedLine(line.line,line.employeeNo,line.name,0,0,null,null,"",
                    List.of(),false,"ERROR","未找到可更新的工号，请核对成员和管理范围");
            }
            line=new ParsedLine(line.line,existing.s("employeeNo"),line.name.isEmpty()?existing.s("name"):line.name,
                    line.departmentCode.isEmpty()?code(deptByCode,existing.nullable("departmentId")):line.departmentCode,
                    line.jobCode.isEmpty()?code(jobByCode,existing.nullable("jobId")):line.jobCode,
                    line.regionCode,line.language,line.managerNo,line.deviceCodes);
        }

        if (line.name.isEmpty()) errors.add("缺少姓名");
        else if (line.name.length() > 80) errors.add("姓名超过 80 字符");

        Row dept = deptByCode.get(line.departmentCode.toLowerCase(Locale.ROOT));
        if (dept == null) {
            errors.add("未知或已停用部门编码：" + line.departmentCode);
        } else if (!a.can("org", dept.id())) {
            errors.add("无权管理该部门：" + line.departmentCode);
        }

        Row job = jobByCode.get(line.jobCode.toLowerCase(Locale.ROOT));
        if (job == null) {
            errors.add("未知或已停用岗位编码：" + line.jobCode);
        }

        Long regionId = null;
        if (!line.regionCode.isEmpty()) {
            Row region = regionByCode.get(line.regionCode.toLowerCase(Locale.ROOT));
            if (region == null) errors.add("未知或已停用地区编码：" + line.regionCode);
            else regionId = region.id();
        }

        String language = null;
        if (!line.language.isEmpty()) {
            Row lang = langByCode.get(line.language.toLowerCase(Locale.ROOT));
            if (lang == null) errors.add("未知或未启用工作语言：" + line.language);
            else language = lang.s("code");
        }

        List<Long> deviceIds = new ArrayList<>();
        boolean hasDevices = !line.deviceCodes.isEmpty();
        if (hasDevices) {
            Set<Long> seenDev = new LinkedHashSet<>();
            for (String rawDev : line.deviceCodes.split("[,，;；]")) {
                String code = rawDev.strip();
                if (code.isEmpty()) continue;
                Row dev = deviceByCode.get(code.toLowerCase(Locale.ROOT));
                if (dev == null) {
                    errors.add("未知或已停用设备编码：" + code);
                } else {
                    seenDev.add(dev.id());
                }
            }
            deviceIds.addAll(seenDev);
            if(deviceIds.isEmpty()) errors.add("设备编码无效，清空服务机型请在成员详情确认");
        }

        String result = "NEW";
        String message = "将新增待激活成员";
        if (existing != null) {
                if (!existing.yes("employed")) {
                    errors.add("离职员工不可通过表格导入重新激活");
                } else if (!a.can("org", existing.n("departmentId"))) {
                    errors.add("无权修改该员工所属原部门数据");
                } else {
                    // UPDATE 模式下空设备列默认保留原绑定（requirements.md A03）
                    Long effectiveRegion = regionId != null ? regionId : existing.nullable("regionId");
                    String effectiveLang = language != null ? language : blankToNull(existing.s("language"));
                    String existingMgrNo =
                            existing.nullable("managerId") == null
                                    ? ""
                                    : existingNoById.getOrDefault(existing.n("managerId"), "");
                    String effectiveMgrNo = line.managerNo.isEmpty() ? existingMgrNo : line.managerNo;
                    List<Long> oldDevs = existingDevicesByMember.getOrDefault(existing.id(), List.of());
                    List<Long> effectiveDevs = hasDevices ? deviceIds : oldDevs;

                    boolean same =
                            existing.s("name").equals(line.name)
                                    && dept != null
                                    && existing.n("departmentId") == dept.id()
                                    && job != null
                                    && existing.n("jobId") == job.id()
                                    && Objects.equals(existing.nullable("regionId"), effectiveRegion)
                                    && Objects.equals(blankToNull(existing.s("language")), effectiveLang)
                                    && existingMgrNo.equalsIgnoreCase(effectiveMgrNo)
                                    && new HashSet<>(oldDevs).equals(new HashSet<>(effectiveDevs));
                    regionId = effectiveRegion;
                    language = effectiveLang;
                    if (same) {
                        result = "SAME";
                        message = "无变化";
                    } else if ("CREATE".equals(mode)) {
                        errors.add("工号已存在，如需更新请改用更新模式");
                    } else {
                        result = "UPDATE";
                        message = "将更新成员资料";
                    }
                }
        }

        if (!errors.isEmpty()) {
            result = "ERROR";
            message = String.join("；", errors);
        }
        return new ValidatedLine(
                line.line,
                line.employeeNo,
                line.name,
                dept == null ? 0L : dept.id(),
                job == null ? 0L : job.id(),
                regionId,
                language,
                line.managerNo,
                deviceIds,
                hasDevices,
                result,
                message);
    }

    private void checkManagersAndCycles(
            List<ValidatedLine> rows,
            Map<String, Row> existingByNo,
            Map<Long, String> existingNoById,
            Set<String> validBatchNos) {
        // 先检查主管存在性与自指
        for (ValidatedLine v : rows) {
            if ("ERROR".equals(v.result) || v.managerNo.isEmpty()) continue;
            if (v.managerNo.equalsIgnoreCase(v.employeeNo)) {
                v.markError("主管工号不能指向本人");
                continue;
            }
            Row existingMgr = existingByNo.get(v.managerNo);
            boolean existsInDb = existingMgr != null && existingMgr.yes("employed");
            boolean existsInBatch = validBatchNos.contains(v.managerNo);
            if (!existsInDb && !existsInBatch) {
                v.markError("主管工号不存在或已离职：" + v.managerNo);
            }
        }

        // 构建全量主管有向图（现有 + 本批覆盖）检测环路
        Map<String, String> graph = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Row m : existingByNo.values()) {
            if (m.yes("employed") && m.nullable("managerId") != null) {
                String mgrNo = existingNoById.get(m.n("managerId"));
                if (mgrNo != null) {
                    graph.put(m.s("employeeNo"), mgrNo);
                }
            }
        }
        for (ValidatedLine v : rows) {
            if (!"ERROR".equals(v.result) && !v.managerNo.isEmpty()) {
                graph.put(v.employeeNo, v.managerNo);
            }
        }

        for (ValidatedLine v : rows) {
            if ("ERROR".equals(v.result) || v.managerNo.isEmpty()) continue;
            Set<String> seen = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            seen.add(v.employeeNo);
            String cur = graph.get(v.employeeNo);
            while (cur != null && !cur.isEmpty()) {
                if (!seen.add(cur)) {
                    v.markError("主管关系存在循环引用");
                    break;
                }
                cur = graph.get(cur);
            }
        }
    }

    private List<ParsedLine> parseFile(MultipartFile file,MemberColumns layout) {
        String filename = Objects.toString(file.getOriginalFilename(), "").toLowerCase(Locale.ROOT);
        check(filename.endsWith(".xlsx")||filename.endsWith(".csv"),"请使用 UTF-8 CSV 或 XLSX 表格");
        try {
            return filename.endsWith(".xlsx")?parseXlsx(file,layout):parseCsv(file,layout);
        } catch (cn.xulan.core.Failure e) {throw e;}
        catch (RuntimeException malformed) {throw bad("无法读取表格，请核对编码、表头和文件格式");}
    }

    private List<ParsedLine> parseCsv(MultipartFile file,MemberColumns layout) {
        List<ParsedLine> result = new ArrayList<>();
        try (BufferedReader reader =
                        new BufferedReader(new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8.newDecoder()));
                CSVParser parser =
                        CSVFormat.DEFAULT
                                .builder()
                                .setHeader()
                                .setSkipHeaderRecord(true)
                                .setIgnoreEmptyLines(true)
                                .setTrim(true)
                                .get()
                                .parse(reader)) {
            layout.bind(parser.getHeaderNames());
            if(layout.headersOnly)return List.of();
            int lineNo = 1;
            for (CSVRecord rec : parser) {
                lineNo++;
                ParsedLine parsed = extractLine(lineNo, layout, idx -> idx < rec.size() ? rec.get(idx) : "");
                if (!parsed.isBlankRow()) {
                    check(result.size()<MAX_ROWS,"单次导入最多支持 1000 行，请分批处理");
                    result.add(parsed);
                }
            }
            return result;
        } catch (IOException ex) {
            throw bad("无法解析 CSV 文件，请使用 UTF-8 编码的标准模板");
        }
    }

    private List<ParsedLine> parseXlsx(MultipartFile file,MemberColumns layout) {
        List<ParsedLine> result = new ArrayList<>();
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (Workbook wb = new XSSFWorkbook(file.getInputStream())) {
            check(wb.getNumberOfSheets() > 0, "XLSX 文件中不含工作表");
            Sheet sheet = wb.getSheetAt(0);
            org.apache.poi.ss.usermodel.Row headerRow = sheet.getRow(sheet.getFirstRowNum());
            check(headerRow != null, "XLSX 首个工作表缺少表头行");
            List<String> headers = new ArrayList<>();
            int colCount = headerRow.getLastCellNum();
            for (int c = 0; c < colCount; c++) {
                Cell cell = headerRow.getCell(c);
                headers.add(cell == null ? "" : formatter.formatCellValue(cell));
            }
            layout.bind(headers);
            if(layout.headersOnly)return List.of();

            for (int r = sheet.getFirstRowNum() + 1; r <= sheet.getLastRowNum(); r++) {
                org.apache.poi.ss.usermodel.Row row = sheet.getRow(r);
                if (row == null) continue;
                ParsedLine parsed =
                        extractLine(
                                r + 1,
                                layout,
                                idx -> {
                                    Cell cell = row.getCell(idx);
                                    return cell == null ? "" : formatter.formatCellValue(cell);
                                });
                if (!parsed.isBlankRow()) {
                    check(result.size()<MAX_ROWS,"单次导入最多支持 1000 行，请分批处理");
                    result.add(parsed);
                }
            }
            return result;
        } catch (IOException ex) {
            throw bad("无法解析 XLSX 文件，请确认格式未损坏");
        }
    }

    private static ParsedLine extractLine(int line,MemberColumns layout,java.util.function.IntFunction<String> read) {
        return new ParsedLine(line,layout.value("employeeNo",read),layout.value("name",read),
                layout.value("departmentCode",read),layout.value("jobCode",read),layout.value("regionCode",read),
                layout.value("language",read),layout.value("managerNo",read),layout.value("deviceCodes",read));
    }

    private Map<String, Row> indexActiveDict(long tenantId, String kind, long catalogVersion) {
        Map<String, Row> map = new HashMap<>();
        for (Row row : cache.list(tenantId, kind, catalogVersion)) {
            if (row.yes("active")) {
                map.put(row.s("code").toLowerCase(Locale.ROOT), row);
            }
        }
        return map;
    }

    private static List<Long> parseLongList(Object raw) {
        if (raw == null) return List.of();
        if (raw instanceof List<?> list) {
            List<Long> ids = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Number n) ids.add(n.longValue());
                else if (item != null) ids.add(Long.parseLong(item.toString()));
            }
            return ids;
        }
        return List.of();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private record ParsedLine(
            int line,
            String employeeNo,
            String name,
            String departmentCode,
            String jobCode,
            String regionCode,
            String language,
            String managerNo,
            String deviceCodes) {
        boolean isBlankRow() {
            return Arrays.asList(employeeNo, name, departmentCode, jobCode, regionCode, language, managerNo, deviceCodes)
                    .stream()
                    .allMatch(String::isEmpty);
        }
    }

    private static final class ValidatedLine {
        final int line;
        final String employeeNo;
        final String name;
        final long departmentId;
        final long jobId;
        final Long regionId;
        final String language;
        final String managerNo;
        final List<Long> deviceIds;
        final boolean hasDevices;
        String result;
        String message;
        List<String> changes=List.of();

        ValidatedLine(
                int line,
                String employeeNo,
                String name,
                long departmentId,
                long jobId,
                Long regionId,
                String language,
                String managerNo,
                List<Long> deviceIds,
                boolean hasDevices,
                String result,
                String message) {
            this.line = line;
            this.employeeNo = employeeNo;
            this.name = name;
            this.departmentId = departmentId;
            this.jobId = jobId;
            this.regionId = regionId;
            this.language = language;
            this.managerNo = managerNo;
            this.deviceIds = deviceIds;
            this.hasDevices = hasDevices;
            this.result = result;
            this.message = message;
        }

        void markError(String err) {
            if ("ERROR".equals(this.result)) {
                this.message = this.message + "；" + err;
            } else {
                this.result = "ERROR";
                this.message = err;
            }
        }

        Row toPersistRow() {
            return Row.of(
                    "line", line,
                    "employeeNo", employeeNo,
                    "name", name,
                    "departmentId", departmentId,
                    "jobId", jobId,
                    "regionId", regionId,
                    "language", language,
                    "managerNo", managerNo,
                    "deviceIds", deviceIds,
                    "hasDevices", hasDevices,
                    "result", result,
                    "message", message);
        }
    }
}
