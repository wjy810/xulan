package cn.xulan.org;

import static cn.xulan.core.Failure.*;

import cn.xulan.core.Db;
import cn.xulan.core.Row;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.IntFunction;
import org.springframework.web.multipart.MultipartFile;

/** Resolve CSV and XLSX headers once. Only these profile fields are writable by an import. */
final class MemberColumns {
    private static final Map<String,List<String>> ALIASES = Map.of(
        "employeeNo", List.of("employee_no", "工号"),
        "name", List.of("姓名"),
        "departmentCode", List.of("department_code", "department", "部门编码"),
        "jobCode", List.of("job_code", "job", "岗位编码"),
        "regionCode", List.of("region_code", "region", "地区编码"),
        "language", List.of("lang", "工作语言"),
        "managerNo", List.of("manager_no", "主管工号", "直属主管工号"),
        "deviceCodes", List.of("device_codes", "devices", "服务设备编码", "服务机型"));
    private final Row supplied;
    private final boolean update;
    final boolean headersOnly;
    final Set<String> updateFields = new LinkedHashSet<>();
    final Row mapping = new Row();
    private List<String> headers=List.of();

    private MemberColumns(Row supplied, boolean update, boolean headersOnly) {
        this.supplied=supplied;
        this.update=update;
        this.headersOnly=headersOnly;
    }

    static MemberColumns inspect() {
        return new MemberColumns(null,false,true);
    }

    static MemberColumns create(Db db, String mode, String columns, String selected) {
        Row supplied=null;
        if(columns!=null&&!columns.isBlank()) {
            try { supplied=db.parse(columns,Row.class); }
            catch(IllegalStateException ex) { throw bad("列映射格式无效，请重新选择表头"); }
            check(supplied!=null,"请重新选择表头");
        }
        var layout=new MemberColumns(supplied,"UPDATE".equals(mode),false);
        for(String field:Objects.toString(selected,"").split(",")) {
            if(field.isBlank())continue;
            String key=field.strip();
            check(layout.update&&ALIASES.containsKey(key)&&!"employeeNo".equals(key),"不能通过表格更新该字段");
            layout.updateFields.add(key);
        }
        check(!layout.update||!layout.updateFields.isEmpty(),"请明确勾选至少一个需要更新的字段");
        return layout;
    }

    void bind(List<String> raw) {
        headers=raw.stream().map(h->h.replace("\uFEFF","").strip()).toList();
        check(!headers.isEmpty()&&headers.stream().anyMatch(h->!h.isEmpty()),"请在首行填写表头");
        if(supplied==null){
            for(String key:ALIASES.keySet()){
                for(int index=0;index<headers.size();index++){
                    String title=headers.get(index).toLowerCase(Locale.ROOT);
                    if(!key.equalsIgnoreCase(title)&&!ALIASES.get(key).contains(title))continue;
                    if(mapping.containsKey(key)) {
                        check(headersOnly,"多个表头对应同一字段，请手动选择来源列");
                        mapping.remove(key);
                        break;
                    }
                    mapping.put(key,index);
                }
            }
        }else{
            Set<Integer> used=new HashSet<>();
            for(var entry:supplied.entrySet()) {
                check(ALIASES.containsKey(entry.getKey()),"列映射含不支持的字段");
                check(entry.getValue() instanceof Integer,"来源列必须是表格中的列序号");
                int index=(int)entry.getValue();
                check(index>=0&&index<headers.size()&&!headers.get(index).isBlank(),"请选择有效且有表头的来源列");
                check(used.add(index),"一个来源列只能对应一个字段");
                mapping.put(entry.getKey(),index);
            }
        }
        if(headersOnly)return;
        check(mapping.containsKey("employeeNo"),"请映射工号列");
        if(update)check(mapping.keySet().containsAll(updateFields),"请为所有勾选的更新字段指定来源列");
        else check(mapping.keySet().containsAll(List.of("name","departmentCode","jobCode")),"新增成员必须映射姓名、部门编码和岗位编码");
    }

    String value(String key, IntFunction<String> read) {
        if(!mapping.containsKey(key)||update&&!"employeeNo".equals(key)&&!updateFields.contains(key))return "";
        return Objects.toString(read.apply((int)mapping.n(key)),"").strip();
    }
    Row describe(String hash) {
        return Row.of("headers",headers,"mapping",mapping,"sourceHash",hash);
    }
    static String hash(MultipartFile file) {
        try(var in=new DigestInputStream(file.getInputStream(),MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(in.getMessageDigest().digest());
        } catch(IOException e) {throw bad("无法读取表格内容，请重新上传");}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
