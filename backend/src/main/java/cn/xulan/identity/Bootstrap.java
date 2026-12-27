package cn.xulan.identity;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import static cn.xulan.core.Failure.*;

@Component
@Order(1)
public class Bootstrap implements ApplicationRunner {
    private final Db db;
    private final PasswordEncoder passwords;
    private final boolean demo;
    private final String password,code,name;
    public Bootstrap(Db db,PasswordEncoder passwords,@Value("${app.demo}") boolean demo,
                     @Value("${app.demo-password}") String demoPass,@Value("${app.bootstrap-password}") String adminPass,
                     @Value("${app.bootstrap-code}") String code,@Value("${app.bootstrap-name}") String name) {
        this.db=db;this.passwords=passwords;this.demo=demo;this.password=demo?demoPass:adminPass;
        this.code=code;this.name=name;
    }
    @Override @Transactional
    public void run(ApplicationArguments args) {
        if(!demo && code.isBlank()) {
            if(cn.xulan.DeploymentGuard.packaged()&&db.count("SELECT COUNT(*) FROM tenant")==0)
                throw new IllegalStateException("空库需要配置 BOOTSTRAP_CODE、BOOTSTRAP_NAME 和首次管理员口令");
            return;
        }
        check(password.length()>=10,"初始化口令必须至少 10 个字符");
        if(demo) {
            create("HAILAN","海岚设备",true);
            create("COAST","海岸仪器",false);
        } else create(required(code,40,"企业代码"),required(name,100,"企业名"),false);
    }
    private long dict(long tenant,String kind,String code,String name,long parent) {
        return db.insert("INSERT INTO dictionary(tenant_id,kind,code,name,parent_id) VALUES(?,?,?,?,?)",tenant,kind,code,name,parent);
    }
    private long user(long t,String no,String name,long department,long job,long region,String language,Long manager,
                      String hash,boolean employed,List<Long> devices,String... roles) {
        long id=db.insert("""
            INSERT INTO member(tenant_id,employee_no,name,department_id,job_id,region_id,language,manager_id,status,employed,password_hash)
            VALUES(?,?,?,?,?,?,?,?,?,?,?)
            """,t,no,name,department,job,region,language,manager,employed?"ACTIVE":"DISABLED",employed,hash);
        for(long device:devices)
            db.update("INSERT INTO service_device(tenant_id,member_id,device_id) VALUES(?,?,?)",t,id,device);
        for(String role:roles) db.update("""
            INSERT INTO role_grant(tenant_id,member_id,role_id)
            SELECT tenant_id,?,id FROM app_role WHERE tenant_id=? AND code=?
            """,id,t,role);
        return id;
    }
    private void create(String code,String name,boolean pilot) {
        if(db.count("SELECT count(*) FROM tenant WHERE code=?",code)>0) return;
        long t=db.insert("INSERT INTO tenant(code,name,languages,contact) VALUES(?,?,?,?)",
            code,name,db.json(List.of("zh","en","ja")),"企业管理员");
        var labels=Map.of("ADMIN","企业管理员","ORG","组织管理员","OWNER","资料负责人","REVIEWER","技术审核人",
            "TRANSLATOR","翻译人员","PROOFREADER","语言校对人","DISTRIBUTOR","分发专员","APPROVER","售后负责人",
            "SUPERVISOR","区域主管","EMPLOYEE","员工");
        Access.ROLES.forEach((role,perms)->db.update(
            "INSERT INTO app_role(tenant_id,code,name,permissions,builtin) VALUES(?,?,?,?,1)",
            t,role,labels.get(role),db.json(perms)));
        long root=dict(t,"departments","HQ",name,0);
        long adminJob=dict(t,"jobs","ADMIN","系统管理",0);
        long cn=dict(t,"regions","CN","中国",0);
        dict(t,"languages","zh","简体中文",0);
        dict(t,"languages","en","英语",0);
        dict(t,"languages","ja","日语",0);
        long admin=user(t,"admin","系统管理员",root,adminJob,cn,"zh",null,passwords.encode(password),true,List.of(),"ADMIN","EMPLOYEE");
        long service=0,job=0;
        if(pilot) {
            // The reproducible pilot starts at B-030. Normal enterprises start with B-001.
            db.update("UPDATE tenant SET next_batch=30 WHERE id=?",t);
            long docs=dict(t,"departments","DOC","技术资料组",root);
            service=dict(t,"departments","SERVICE","售后技术部",root);
            long management=dict(t,"departments","OPS","运营管理部",root);
            job=dict(t,"jobs","ENGINEER","售后工程师",0);
            long tech=dict(t,"jobs","EDITOR","技术文档工程师",0);
            long supervisor=dict(t,"jobs","LEAD","售后主管",0);
            long sales=dict(t,"jobs","SALES","销售顾问",0);
            long jp=dict(t,"regions","JP","日本",0), eu=dict(t,"regions","EU","欧洲",0);
            long deviceA=dict(t,"devices","C200-A","C200 A 型",0);
            long deviceB=dict(t,"devices","C200-B","C200 B 型",0);
            dict(t,"devices","M500-S","M500 标准型",0);
            dict(t,"categories","MANUAL","技术手册",0);
            dict(t,"categories","TRAINING","售后培训",0);
            dict(t,"categories","STANDARD","服务规范",0);
            dict(t,"categories","MEDIA","产品图片",0);
            long lead=user(t,"lead","陈远",management,supervisor,cn,"zh",admin,passwords.encode(password),true,List.of(),
                "REVIEWER","PROOFREADER","APPROVER","SUPERVISOR","EMPLOYEE");
            user(t,"owner","许知夏",docs,tech,cn,"zh",lead,passwords.encode(password),true,List.of(),
                "OWNER","DISTRIBUTOR","EMPLOYEE");
            user(t,"translator","高桥遥",docs,tech,jp,"ja",lead,passwords.encode(password),true,List.of(),"TRANSLATOR","EMPLOYEE");
            user(t,"editor","宋闻",docs,tech,cn,"zh",lead,passwords.encode(password),true,List.of(),"OWNER","EMPLOYEE");
            user(t,"region","顾平",management,supervisor,cn,"zh",lead,passwords.encode(password),true,List.of(),"SUPERVISOR","ORG");
            db.update("UPDATE role_grant g JOIN member m ON m.id=g.member_id AND m.tenant_id=g.tenant_id SET g.scope_id=? WHERE g.tenant_id=? AND m.employee_no='region'",service,t);
            String[] names={"林岚","赵航","唐宁","吴越","陆辰","Alex Chen","Noah Lee","佐藤","石川","周明","陈浩","林泽"};
            for(int i=1;i<=names.length;i++){
                boolean english=i==6||i==7, japanese=i==8||i==9;
                user(t,"E%03d".formatted(i),names[i-1],service,i==11?sales:job,
                    english?eu:japanese?jp:cn,english?"en":japanese?"ja":"zh",lead,passwords.encode(password),i!=12,
                    List.of(i==10?deviceA:deviceB),"EMPLOYEE");
            }
        }
        // New live tenants have no active policy until a distributor explicitly chooses its audience.
        if(!demo)return;
        for(boolean mandatory:new boolean[]{true,false}) {
            db.update("""
                INSERT INTO policy(tenant_id,family,name,version,required,allow_download,partial,hours,department_id,job_id,description,owner_id,created_at)
                VALUES(?,?,?,1,?,?,1,48,?,?,?,?,?)
                """,t,UUID.randomUUID().toString(),mandatory?"必读手册":"普通资料",mandatory,!mandatory,
                pilot&&mandatory?service:null,pilot&&mandatory?job:null,mandatory?"按设备和工作语言匹配，需本人签收":"站内通知，可按授权下载",admin,db.now());
        }
    }
}
