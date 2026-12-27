package cn.xulan.delivery;

import cn.xulan.asset.AssetAccess;
import cn.xulan.core.*;
import cn.xulan.identity.Access;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class PreviewEngine {
    public record Result(List<Row> rows,List<String> blockers,Row context,String fingerprint,String priorFormat) {
        // Older, stricter hashes remain usable only when every original attribute still matches.
        public boolean matches(String saved){return fingerprint.equals(saved)||priorFormat.equals(saved);}
    }
    private final Db db;
    private final AssetAccess assets;
    private final Eligibility eligibility;
    private final Policies policies;
    private final Access access;
    private final ReleaseFiles releases;
    public PreviewEngine(Db db,AssetAccess assets,Eligibility eligibility,Policies policies,Access access,ReleaseFiles releases) {
        this.db=db;this.assets=assets;this.eligibility=eligibility;this.policies=policies;this.access=access;this.releases=releases;
    }

    public Row validate(Actor a,Rules r,boolean newPlan) {
        long t=a.tenant();
        check(r.policyId()!=null,"请选择分发策略");
        Row p=policies.get(a,r.policyId(),false);
        check(!newPlan||p.yes("active"),"策略已停用，请改选启用版本");
        check(!p.yes("required")||r.required(),"该策略必须由本人签收");
        check(!r.allowDownload()||p.yes("allowDownload"),"下载权超出策略上限");
        check(!r.partial()||p.yes("partial"),"当前策略要求整批就绪");
        check(!r.departmentIds().isEmpty()||!r.memberIds().isEmpty(),"请至少指定一个部门或接收人");
        if(p.n("jobId")!=0) check(r.jobIds().equals(List.of(p.n("jobId"))),"岗位条件不得超出策略范围");
        PolicyAudience limits=PolicyAudience.read(db,p);
        if(limits!=null)limits.requireSubset(r);
        Row rev=releases.revision(t,r.revisionId());
        a.require("distribute",rev.n("departmentId"));
        Instant at=r.startsAt()==null?db.now():r.startsAt();
        check(r.startsAt()==null||at.isAfter(db.now()),"计划已过期，请重新排期");
        releases.verify(rev,at,r);
        if(rev.yes("general")) check(r.deviceIds().isEmpty(),"通用资料无需选择设备");
        else {
            check(!r.deviceIds().isEmpty(),"请指定适用设备");
            var ids=db.all("SELECT device_id FROM revision_device WHERE tenant_id=? AND revision_id=?",t,rev.id())
                .stream().map(x->x.n("deviceId")).toList();
            check(ids.containsAll(r.deviceIds()),"选择的设备超出该修订适用范围");
        }
        for(long device:BatchAccess.scopes(r)) if(releases.retired(t,rev.id(),device))
            throw conflict("VERSION_CONFLICT","该修订已在选择的范围退役，请选择其他修订");
        for(long id:r.deviceIds()) assets.dictionary(t,"devices",id);
        for(long id:r.departmentIds()) assets.dictionary(t,"departments",id);
        for(long id:r.jobIds()) assets.dictionary(t,"jobs",id);
        for(long id:r.regionIds()) assets.dictionary(t,"regions",id);
        var audience=eligibility.scope(t,r,p);
        var departments=audience.selected();
        for(long dep:departments) {
            a.require("distribute",dep);
            check(audience.permits(dep),"目标部门超出策略范围");
        }
        var explicit=new HashSet<>(r.memberIds());
        explicit.addAll(r.excludeIds());
        var responsibleDepartments=new HashSet<>(departments);
        if(!explicit.isEmpty()) {
            var args=new ArrayList<Object>(List.of(t));args.addAll(explicit);
            var people=db.all("SELECT id,department_id FROM member WHERE tenant_id=? AND id IN "+Db.marks(explicit),args.toArray());
            allow(people.size()==explicit.size());
            for(Row m:people) {
                a.require("distribute",m.n("departmentId"));
                if(r.memberIds().contains(m.id())){
                    responsibleDepartments.add(m.n("departmentId"));
                    check(audience.permits(m),"点选人员超出策略范围");
                } else check(audience.manages(m.n("departmentId")),"排除人员超出策略管理范围");
            }
        }
        Actor responsible=access.assignee(a,r.responsibleId(),"track",responsibleDepartments.stream().findFirst().orElse(rev.n("departmentId")));
        for(long dep:responsibleDepartments) check(responsible.can("track",dep),"异常责任人的管理范围不足");
        if(r.relatedId()!=null) {
            check(db.count("""
                SELECT count(*) FROM distribution_batch b JOIN revision v ON v.tenant_id=b.tenant_id AND v.id=b.revision_id
                WHERE b.tenant_id=? AND b.id=? AND v.asset_id=? AND b.approval_id IS NOT NULL
                """,t,r.relatedId(),rev.n("assetId"))==1,"关联批次需对应同一资产且已送审");
        }
        check(!r.repeat()||r.required(),"普通通知无需再次签收");
        return rev.with("policyVersion",p.n("version"),"policyName",p.s("name"),"policyDepartmentId",p.n("departmentId"));
    }
    private List<Row> candidates(long t,Set<Long> departments,Rules r) {
        var args=new ArrayList<Object>(List.of(t));args.addAll(departments);args.addAll(r.memberIds());
        return db.all("""
            SELECT m.id,m.employee_no,m.name,m.department_id,d.name department,m.job_id,j.name job,m.region_id,reg.name region,
             m.language,m.employed,m.status,m.manager_id,
             (SELECT GROUP_CONCAT(s.device_id ORDER BY s.device_id) FROM service_device s
              WHERE s.tenant_id=m.tenant_id AND s.member_id=m.id) service_ids
            FROM member m JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
             JOIN dictionary j ON j.tenant_id=m.tenant_id AND j.id=m.job_id
             LEFT JOIN dictionary reg ON reg.tenant_id=m.tenant_id AND reg.id=m.region_id
            WHERE m.tenant_id=? AND (m.department_id IN
            """+Db.marks(departments)+" OR m.id IN "+Db.marks(r.memberIds())+") ORDER BY m.id",args.toArray());
    }
    private Map<Long,Row> scopes(long t,long assetId) {
        var map=new TreeMap<Long,Row>();
        for(Row r:db.all("""
            SELECT s.device_id,s.revision_id,s.batch_id,r.number,r.ends_at
            FROM revision_scope s JOIN revision r ON r.tenant_id=s.tenant_id AND r.id=s.revision_id
            WHERE s.tenant_id=? AND s.asset_id=? ORDER BY s.device_id
            """,t,assetId)) map.put(r.n("deviceId"),r);
        return map;
    }
    private List<Row> active(long t,long assetId,Instant at) {
        return db.all("""
            SELECT de.id,de.member_id,de.device_id,de.revision_id,de.file_id,de.language,de.required,de.allow_download,
             de.batch_id,r.number,m.name,m.department_id,m.employee_no
            FROM delivery de JOIN access_grant g ON g.tenant_id=de.tenant_id AND g.delivery_id=de.id
            JOIN revision r ON r.tenant_id=de.tenant_id AND r.id=de.revision_id
            JOIN member m ON m.tenant_id=de.tenant_id AND m.id=de.member_id
            WHERE de.tenant_id=? AND de.asset_id=? AND g.status='ACTIVE' AND g.starts_at<=?
             AND (g.ends_at IS NULL OR g.ends_at>?) ORDER BY de.id
            """,t,assetId,at,at);
    }
    private static Row outcome(Row row,String result,String reason) {
        return row.with("result",result,"reason",reason,"delivery","NONE","notice","NONE","access","NONE",
            "canRemind",false,"canSupplement",false,"canRecall",false);
    }
    static String excluded(Row m,Rules r) {
        if(r.excludeIds().contains(m.id())) return "本次明确排除";
        if(!m.yes("employed")) return "已离职，检查旧授权";
        if(!m.is("status","ACTIVE")) return "账号未激活或已停用";
        if(!r.jobIds().isEmpty()&&m.n("jobId")>0&&!r.jobIds().contains(m.n("jobId"))) return "岗位不符";
        if(!r.regionIds().isEmpty()&&m.n("regionId")>0&&!r.regionIds().contains(m.n("regionId"))) return "地区不符";
        return "";
    }
    private static String device(Map<Long,String> names,long id){return id==0?"通用资料":names.getOrDefault(id,"未登记");}
    public Result calculate(Actor a,Rules r,boolean newPlan) {
        Row rev=validate(a,r,newPlan);
        long t=a.tenant(),assetId=rev.n("assetId");
        Instant at=r.startsAt()==null?db.now():r.startsAt();
        var audience=eligibility.scope(t,r);
        var departments=audience.selected();
        var problems=new LinkedHashSet<String>();
        var rows=new ArrayList<Row>();
        var files=releases.bindings(t,rev);
        var old=scopes(t,assetId);
        var scopes=BatchAccess.scopes(r);
        var active=active(t,assetId,at);
        var byMember=new HashMap<Long,List<Row>>();
        for(Row g:active) byMember.computeIfAbsent(g.n("memberId"),k->new ArrayList<>()).add(g);
        var names=new HashMap<Long,String>();
        for(Row d:db.all("SELECT id,name FROM dictionary WHERE tenant_id=? AND kind='devices'",t)) names.put(d.id(),d.s("name"));
        var conflict=new HashSet<Long>();
        var scopeSnapshot=new ArrayList<Row>();
        for(long dev:scopes) {
            Row current=old.get(dev);
            long before=current==null?0:current.n("revisionId");
            if(before!=0 && before!=rev.id() && before!=rev.n("parentId")) conflict.add(dev);
            scopeSnapshot.add(Row.of("deviceId",dev,"device",device(names,dev),"previousId",before,"revisionId",rev.id()));
        }
        if(!conflict.isEmpty()) problems.add("存在版本冲突，请确认与当前版本的替代关系");
        Set<Long> included=new HashSet<>();
        for(Row m:candidates(t,departments,r)) {
            a.require("distribute",m.n("departmentId"));
            check(audience.permits(m),"接收人超出策略范围，请重新选择");
            included.add(m.id());
            var sources=new ArrayList<String>();
            if(departments.contains(m.n("departmentId"))) sources.add("部门 · "+m.s("department"));
            if(r.memberIds().contains(m.id())) sources.add("单独指定");
            Row base=m.only("employeeNo","name","departmentId","department","jobId","job","regionId","region","language","managerId","employed","status")
                .with("memberId",m.id(),"source",String.join("、",sources),"serviceIds",Eligibility.devices(m),
                    "required",r.required(),"allowDownload",r.allowDownload(),"deviceId",0,"device","—","previous","—","target","—");
            String exclusion=excluded(m,r);
            Set<Long> service=Eligibility.devices(m);
            if(!service.isEmpty()) base.with("device",String.join("、",service.stream().map(x->device(names,x)).toList()));
            List<Row> had=byMember.getOrDefault(m.id(),List.of());
            if(!exclusion.isEmpty()){
                if(!unresolvedExits(base,had,scopes,rev.id(),names,rows,exclusion))
                    rows.add(outcome(base,"EXCLUDE",exclusion));
                continue;
            }
            if(m.n("jobId")==0 || m.n("regionId")==0) {
                rows.add(outcome(base,"BLOCK","岗位或地区信息不完整"));continue;
            }
            if(!rev.yes("general")&&service.isEmpty()){rows.add(outcome(base,"BLOCK","未登记服务设备"));continue;}
            var intersect=scopes.stream().filter(id->id==0||service.contains(id)).toList();
            if(intersect.isEmpty()) {
                if(unresolvedExits(base,had,scopes,rev.id(),names,rows,"未服务目标设备"))continue;
                var retained=had.stream().filter(g->service.contains(g.n("deviceId"))).findFirst().orElse(null);
                if(retained==null) rows.add(outcome(base,"EXCLUDE","未服务目标设备"));
                else {
                    base.with("deviceId",retained.n("deviceId"),"previous","V"+retained.n("number"),"target","V"+retained.n("number"));
                    rows.add(outcome(base,"KEEP","不在本次换版范围，原设备版本继续有效"));
                }
                continue;
            }
            for(long dev:intersect) {
                Row row=new Row();row.putAll(base);
                var sourcesForDevice=had.stream().filter(g->g.n("deviceId")==dev).toList();
                String previous=sourcesForDevice.isEmpty()?"—":"V"+sourcesForDevice.getFirst().n("number");
                var retiring=sourcesForDevice.stream().filter(g->g.n("revisionId")!=rev.id()).map(Row::id).toList();
                row.with("deviceId",dev,"device",device(names,dev),"previous",previous,"target","V"+rev.n("number"),
                    "retiring",retiring,"previousId",old.containsKey(dev)?old.get(dev).n("revisionId"):0L);
                if(conflict.contains(dev)){rows.add(outcome(row,"BLOCK","版本冲突，现行修订与声明的替代关系不符"));continue;}
                if(m.s("language").isBlank()){rows.add(outcome(row,"BLOCK","未登记工作语言"));continue;}
                Row file=files.get(m.s("language"));
                if(file!=null) row.putAll(file);
                if(file!=null && file.is("translationStatus","UNAVAILABLE","DISABLED")) {
                    rows.add(outcome(row,"BLOCK","阅读件已停用或文件不可用，需重新审批"));continue;
                }
                if(file==null||file.n("fileId")==0) {
                    rows.add(outcome(row.with("gap",!retiring.isEmpty()),"HELD",file==null?"缺少目标语种译文":"译文待校对通过"));continue;
                }
                var same=sourcesForDevice.stream().filter(g->g.n("fileId")==file.n("fileId") &&
                    g.n("revisionId")==rev.id() && g.s("language").equals(m.s("language"))).toList();
                boolean covered=same.stream().anyMatch(g->g.yes("required"));
                boolean canDownload=same.stream().anyMatch(g->g.yes("allowDownload"));
                if(!r.repeat()&&!same.isEmpty()&&(!r.required()||covered)&&(!r.allowDownload()||canDownload))
                    rows.add(outcome(row,"KEEP","已有相同文件与授权，不重复创建待办"));
                else if(!r.repeat()&&covered&&r.required()) {
                    row.with("required",false,"signatureSources",same.stream().filter(g->g.yes("required")).map(Row::id).toList());
                    rows.add(outcome(row,"READY","仅新增下载权限，原签收义务不变"));
                } else rows.add(outcome(row,"READY",r.repeat()&&covered?"已申请再次确认":retiring.isEmpty()?"条件匹配，阅读件已批准":"替换旧版并发放已审阅读件"));
            }
        }
        var external=new ArrayList<Row>();
        for(Row g:active) {
            if(!scopes.contains(g.n("deviceId"))||g.n("revisionId")==rev.id()||included.contains(g.n("memberId"))) continue;
            if(a.can("distribute",g.n("departmentId"))) {
                external.add(g.only("memberId","employeeNo","departmentId","name","deviceId","revisionId","number","batchId"));
                problems.add("名单外受影响 · "+g.s("employeeNo")+" "+g.s("name")+" 仍持有 "+device(names,g.n("deviceId"))+" V"+g.n("number")+"，请补齐范围");
            } else problems.add("本次换版还影响管理范围外的人员，请上级复核");
        }
        if(rows.stream().anyMatch(row->row.is("result","BLOCK"))) problems.add("请先处理全部待核查项");
        if(rows.stream().noneMatch(row->row.is("result","READY"))) problems.add("没有可发对象");
        if(!r.partial() && rows.stream().anyMatch(row->row.is("result","HELD"))) problems.add("整批等待模式需所有译文通过校对");
        for(int i=0;i<rows.size();i++) rows.get(i).with("id",-(i+1),"line",i+1);
        Row context=Row.of("scopes",scopeSnapshot,"external",external,"policyName",rev.s("policyName"),
            "policyVersion",rev.n("policyVersion"),"assetTitle",rev.s("title"),"revisionNo",rev.n("number"),
            "departmentId",rev.n("departmentId"),"level",rev.s("level"),"endsAt",ReleaseFiles.end(rev,r));
        // Keep the original display names in the evidence. Only stable identity and business
        // attributes determine whether the reviewer must request a new plan.
        var decisions=rows.stream().map(row->{
            Row facts=new Row();
            facts.putAll(row);
            return facts.without("name","department","job","region","device","source");
        }).toList();
        String original=Db.digest(db.json(List.of(r,decisions,problems,context)));
        // An exclusion with an affected old grant is a BLOCK, never an EXCLUDE. Retain the
        // identity, scope and exclusion reason. Language, devices and supervisor no longer
        // affect this decision. Any transition to a different decision still invalidates it.
        String hash=original;
        if(decisions.stream().anyMatch(row->row.is("result","EXCLUDE"))) {
            var relevant=decisions.stream().map(row->row.is("result","EXCLUDE")?
                row.only("memberId","departmentId","result","reason"):row).toList();
            hash=Db.digest(db.json(List.of(r,relevant,problems,context)));
        }
        return new Result(rows,List.copyOf(problems),context,hash,original);
    }

    private static boolean unresolvedExits(Row base,List<Row> grants,List<Long> scopes,long revision,
                                            Map<Long,String> names,List<Row> rows,String why) {
        boolean affected=false;
        for(long dev:scopes) {
            var old=grants.stream().filter(g->g.n("deviceId")==dev&&g.n("revisionId")!=revision).toList();
            if(old.isEmpty())continue;
            Row row=new Row();
            row.putAll(base);
            row.with("deviceId",dev,"device",device(names,dev),"previous","V"+old.getFirst().n("number"),
                "previousId",old.getFirst().n("revisionId"),"retiring",old.stream().map(Row::id).toList(),"gap",true);
            rows.add(outcome(row,"BLOCK",why+"，换版会关闭此人的旧入口。请调整范围或先明确处置旧授权"));
            affected=true;
        }
        return affected;
    }
}
