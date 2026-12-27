package cn.xulan.delivery;

import cn.xulan.asset.AssetAccess;
import cn.xulan.core.*;
import cn.xulan.identity.Access;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class Policies {
    public record Input(String name,boolean required,boolean allowDownload,boolean partial,int hours,
                        Long departmentId,Long jobId,String description,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean draft,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long rowVersion,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) PolicyAudience audience) {}
    public record Disable(String reason,String impactHash) {}
    private final BatchAccess batches;
    private final Db db;
    private final Actions actions;
    private final AssetAccess assets;
    private final Access access;
    public Policies(Db db,Actions actions,AssetAccess assets,BatchAccess batches,Access access){
        this.access=access;
        this.db=db;this.actions=actions;this.assets=assets;this.batches=batches;
    }
    private static boolean manages(Actor a,Row p){return p.n("ownerId")==a.id()||a.can("distribute",0);}

    public List<Row> list(Actor a) {
        a.require("distribute");
        var args=new ArrayList<Object>(List.of(a.tenant()));
        String extra=" AND "+PolicyAudience.visible(a,args);
        var refArgs=new ArrayList<Object>(List.of(a.tenant()));
        String linked="SELECT b.policy_id,MAX(b.created_at) last_used_at,COUNT(*) batch_count "+BatchAccess.FROM+
            " WHERE b.tenant_id=? AND "+batches.visible(a,refArgs)+" GROUP BY b.policy_id";
        refArgs.addAll(args);
        List<Row> policies=db.all("""
            SELECT p.id,p.name,p.version,p.active,p.required,p.allow_download,p.partial,p.hours,p.department_id,p.job_id,
              p.description,p.owner_id,m.name owner,p.created_at,p.family,p.row_version,p.updated_at,p.audience,
              CASE WHEN p.draft THEN 'DRAFT' WHEN p.active THEN 'ACTIVE' ELSE 'DISABLED' END status,
              used.last_used_at,COALESCE(used.batch_count,0) batch_count
            FROM policy p JOIN member m ON m.tenant_id=p.tenant_id AND m.id=p.owner_id
            LEFT JOIN ("""+linked+") used ON used.policy_id=p.id WHERE p.tenant_id=?"+extra+
            " ORDER BY p.draft DESC,p.active DESC,p.id DESC",refArgs.toArray());
        for(Row p:policies)p.with("canManage",manages(a,p),"audience",PolicyAudience.read(db,p));
        return policies;
    }
    public Row get(Actor a,long id,boolean lock){
        a.require("distribute");
        Row p=db.one("SELECT * FROM policy WHERE tenant_id=? AND id=?"+(lock?" FOR UPDATE":""),a.tenant(),id);
        if(!a.can("distribute",0)){
            var args=new ArrayList<Object>(List.of(a.tenant(),id));
            allow(db.count("SELECT COUNT(*) FROM policy p WHERE p.tenant_id=? AND p.id=? AND "+
                PolicyAudience.visible(a,args),args.toArray())==1);
        }
        return p;
    }
    private record Plan(Row previous,String family,int version,String name,String description,boolean draft) {}
    private Plan checkInput(Actor a,Long id,Input in,boolean lock) {
        a.require("distribute");
        long t=a.tenant();
        boolean draft=Boolean.TRUE.equals(in.draft);
        String name=required(in.name,100,"策略名");
        check(draft||in.departmentId!=null,"启用前请选择管理部门");
        if(in.departmentId!=null){assets.dictionary(t,"departments",in.departmentId);a.require("distribute",in.departmentId);}
        if(in.jobId!=null)assets.dictionary(t,"jobs",in.jobId);
        if(in.audience!=null){
            check(in.jobId==null,"请统一使用策略范围中的岗位条件");
            in.audience.validate(db,access,a,in.departmentId,draft);
        }
        check(!in.required||in.hours>0&&in.hours<=8760,"签收期限应在 1 至 8760 小时之间");
        Row old=id==null?null:get(a,id,lock);
        int version=1;
        String family=old==null?UUID.randomUUID().toString():old.s("family");
        if(old!=null) {
            allow(manages(a,old));
            check(old.get("audience")==null||in.audience!=null,"新版须显式确认候选范围");
            if((old.yes("draft")||in.audience!=null)&&in.rowVersion==null||in.rowVersion!=null&&old.n("rowVersion")!=in.rowVersion)throw stale();
            check(old.yes("active")||old.yes("draft"),"已停用或已更新的版本只能复制");
            version=old.yes("draft")?Math.toIntExact(old.n("version")):Math.toIntExact(
                db.count("SELECT MAX(version)+1 FROM policy WHERE tenant_id=? AND family=?",t,family));
            if(!old.yes("draft"))check(db.count("SELECT COUNT(*) FROM policy WHERE tenant_id=? AND family=? AND draft=1",
                t,family)==0,"这个策略已有新版草稿，请继续编辑该草稿");
        }
        check(db.count("""
            SELECT COUNT(*) FROM policy WHERE tenant_id=? AND name=? AND department_id <=> ?
              AND family<>? AND (active=1 OR draft=1)
            """,t,name,in.departmentId,family)==0,"当前部门已有同名策略");
        return new Plan(old,family,version,name,limited(in.description,500,"策略说明"),draft);
    }

    public Row validate(Actor a,Long id,Input in) {
        Plan plan=checkInput(a,id,in,false);
        return Row.of("valid",true,"version",plan.version,"draft",plan.draft);
    }

    public Row save(Actor a,Long id,Input in) {
        return actions.run(a,"policy.save."+id,in,()->{
            a.require("distribute");
            long t=a.tenant();
            db.one("SELECT id FROM tenant WHERE id=? FOR UPDATE",t);
            Plan p=checkInput(a,id,in,true);
            if(!p.draft) {
                db.update("""
                    UPDATE policy SET active=0,row_version=row_version+1,updated_at=?
                    WHERE tenant_id=? AND family=? AND active=1
                    """,db.now(),t,p.family);
            }
            long saved,revision;
            if(p.previous!=null&&p.previous.yes("draft")) {
                saved=p.previous.id();revision=p.previous.n("rowVersion")+1;
                changed(db.update("""
                    UPDATE policy SET name=?,required=?,allow_download=?,partial=?,hours=?,department_id=?,job_id=?,
                      description=?,active=?,draft=?,row_version=row_version+1,updated_at=?
                    WHERE tenant_id=? AND id=? AND draft=1 AND row_version=?
                    """,p.name,in.required,in.allowDownload,in.partial,in.required?in.hours:0,in.departmentId,in.jobId,
                    p.description,!p.draft,p.draft,db.now(),t,saved,in.rowVersion));
            } else {
                revision=1;
                saved=db.insert("""
                    INSERT INTO policy(tenant_id,family,name,version,required,allow_download,partial,hours,department_id,
                      job_id,description,owner_id,created_at,active,draft,updated_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """,t,p.family,p.name,p.version,in.required,in.allowDownload,in.partial,in.required?in.hours:0,
                    in.departmentId,in.jobId,p.description,a.id(),db.now(),!p.draft,p.draft,db.now());
            }
            if(in.audience!=null)changed(db.update("UPDATE policy SET audience=? WHERE tenant_id=? AND id=?",
                db.json(in.audience),t,saved));
            return actions.record(a,"POLICY",saved,p.draft?"保存策略草稿":"启用策略",p.name+" · 第 "+p.version+" 版")
                .with("version",p.version,"rowVersion",revision,"status",p.draft?"DRAFT":"ACTIVE");
        });
    }

    public Row usage(Actor a,long id) {
        return usage(a,get(a,id,false));
    }
    private Row usage(Actor a,Row policy) {
        var args=new ArrayList<Object>(List.of(a.tenant(),policy.id()));
        String from=BatchAccess.FROM+" WHERE b.tenant_id=? AND b.policy_id=? AND "+batches.visible(a,args);
        var rows=db.all("SELECT b.id,b.code,b.title,b.status,b.version,b.followup,b.starts_at "+from+
            " ORDER BY b.created_at DESC,b.id DESC",args.toArray());
        var pending=rows.stream().filter(r->r.is("followup","OPEN")&&
            r.is("status","DRAFT","RESCHEDULE","REVIEW","SCHEDULED","RUNNING")).toList();
        String hash=Db.digest(db.json(List.of(a.tenant(),a.id(),policy.id(),policy.n("rowVersion"),pending)));
        return Row.of("total",rows.size(),"items",rows,"pending",pending,"impactHash",hash);
    }
    public Row disable(Actor a,long id,Disable in) {
        return actions.run(a,"policy.disable."+id,in,()->{
            a.require("distribute");
            db.one("SELECT id FROM tenant WHERE id=? FOR UPDATE",a.tenant());
            Row policy=get(a,id,true);
            allow(manages(a,policy));
            Row result=usage(a,policy);
            if(!result.s("impactHash").equals(in.impactHash()))throw stale();
            changed(db.update("""
                UPDATE policy SET active=0,draft=0,row_version=row_version+1,updated_at=?
                WHERE tenant_id=? AND id=? AND (active=1 OR draft=1)
                """,db.now(),a.tenant(),id));
            actions.log(a,"POLICY",id,policy.yes("draft")?"作废策略草稿":"停用分发策略",
                "不再用于新批次 · 待复核 "+((List<?>)result.get("pending")).size()+" 个批次",required(in.reason(),500,"停用原因"));
            return Row.id(id);
        });
    }
}
