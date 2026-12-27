package cn.xulan.delivery;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class Casework {
    public record Filters(String q,String status,Long departmentId,Long batchId,String type,Long issueId,Long regionId,
                          Long assigneeId,Boolean overdue) {}
    private final Db db;
    private final Actions actions;
    public Casework(Db db,Actions actions){this.db=db;this.actions=actions;}

    private static String inScope(String field,Set<Long> scope,List<Object> args) {
        if(scope.contains(0L))return "1=1";
        if(scope.isEmpty())return "1=0";
        args.addAll(scope);
        return field+" IN "+Db.marks(scope);
    }
    @SuppressWarnings("unchecked")
    public Row list(Actor a,boolean changes,Filters filter,int page,int size) {
        Row result=matching(a,changes,filter).page(db,"c.id DESC",page,size);
        if(!changes)for(Row row:(List<Row>)result.get("items")) {
            boolean open=row.is("status","OPEN","PROCESSING");
            row.with("overdue",open&&row.get("dueAt")!=null&&!db.now().isBefore(row.instant("dueAt")),
                "canResolve",open&&(row.get("assigneeId")==null||row.n("assigneeId")==a.id()));
        }
        return result;
    }
    public Db.Selection open(Actor a,boolean changes) {
        return matching(a,changes,new Filters("",changes?"OPEN":"UNRESOLVED",null,null,null,null,null,null,null));
    }
    private Db.Selection matching(Actor a,boolean changes,Filters filter) {
        allow(a.has("track")||a.has(changes?"org":"author"));
        var args=new ArrayList<Object>();args.add(a.tenant());
        String select="c.id,c.status,c.created_at,c.resolution,c.resolved_at,z.name resolved_by,m.id member_id,m.department_id,dep.name department,m.employee_no,";
        select+=changes?"m.name,c.reason":"""
            m.name AS `member`,c.type,c.title,c.detail,c.batch_id,c.inbox_id,c.recall_id,b.code batch_code,
            x.title asset_title,rev.number revision_no,c.version,c.assignee_id,handler.name assignee,
            c.assigned_at,c.due_at,c.closed_at,c.close_reason,closer.name closed_by,region.name region
            """;
        String from="FROM "+(changes?"member_change":"issue")+" c "+"""
            JOIN member m ON m.tenant_id=c.tenant_id AND m.id=c.member_id
            JOIN dictionary dep ON dep.tenant_id=m.tenant_id AND dep.id=m.department_id
            LEFT JOIN member z ON z.tenant_id=c.tenant_id AND z.id=c.resolved_by
            """;
        if(!changes)from+="""
            JOIN distribution_batch b ON b.tenant_id=c.tenant_id AND b.id=c.batch_id
            JOIN revision rev ON rev.tenant_id=b.tenant_id AND rev.id=b.revision_id
            JOIN asset x ON x.tenant_id=b.tenant_id AND x.id=rev.asset_id
            LEFT JOIN batch_member bm ON bm.tenant_id=c.tenant_id AND bm.batch_id=c.batch_id AND bm.member_id=c.member_id
            LEFT JOIN member handler ON handler.tenant_id=c.tenant_id AND handler.id=c.assignee_id
            LEFT JOIN member closer ON closer.tenant_id=c.tenant_id AND closer.id=c.closed_by
            LEFT JOIN dictionary region ON region.tenant_id=m.tenant_id AND region.id=m.region_id
            """;
        from+=" WHERE c.tenant_id=? AND ("+(changes?inScope("m.department_id",a.scope("track"),args):
            BatchAccess.trackLine(a,args,"bm.department_id","m.department_id"));
        if(changes)from+=" OR "+inScope("m.department_id",a.scope("org"),args);
        else {
            from+=" OR (x.owner_id=? AND ";args.add(a.id());
            from+=inScope("x.department_id",a.scope("author"),args)+")";
        }
        from+=")";
        if(!changes&&"UNRESOLVED".equals(filter.status))from+=" AND c.status IN ('OPEN','PROCESSING')";
        else if(filter.status!=null&&!filter.status.isBlank()){from+=" AND c.status=?";args.add(filter.status);}
        if(!changes&&filter.issueId!=null){from+=" AND c.id=?";args.add(filter.issueId);}
        if(!changes&&filter.assigneeId!=null){from+=" AND c.assignee_id=?";args.add(filter.assigneeId);}
        if(filter.regionId!=null){from+=" AND m.region_id=?";args.add(filter.regionId);}
        if(!changes&&Boolean.TRUE.equals(filter.overdue)){
            from+=" AND c.status IN ('OPEN','PROCESSING') AND c.due_at<=?";args.add(db.now());
        }
        if(filter.departmentId!=null){from+=" AND m.department_id=?";args.add(filter.departmentId);}
        if(!changes&&filter.batchId!=null){from+=" AND c.batch_id=?";args.add(filter.batchId);}
        if(!changes&&filter.type!=null&&!filter.type.isBlank()){from+=" AND c.type=?";args.add(filter.type);}
        if(filter.q!=null&&!filter.q.isBlank()){
            from+=" AND (m.name LIKE ? OR m.employee_no LIKE ? OR "+(changes?"c.reason LIKE ?":
                "c.title LIKE ? OR c.detail LIKE ? OR c.resolution LIKE ? OR handler.name LIKE ? OR b.code LIKE ?")+")";
            for(int i=0;i<(changes?3:7);i++)args.add(Db.like(filter.q));
        }
        return new Db.Selection(select,from,args);
    }
    public Row resolveChange(Actor a,long id,String why) {
        return actions.run(a,"member_change.resolve."+id,why,()->{
            String reason=required(why,500,"解决说明");
            long t=a.tenant();
            Row c=db.one("SELECT m.department_id FROM member_change c JOIN member m ON m.tenant_id=c.tenant_id AND m.id=c.member_id WHERE c.tenant_id=? AND c.id=? FOR UPDATE",t,id);
            allow(a.can("track",c.n("departmentId"))||a.can("org",c.n("departmentId")));
            changed(db.update("UPDATE member_change SET status='RESOLVED',resolution=?,resolved_by=?,resolved_at=? WHERE tenant_id=? AND id=? AND status='OPEN'",
                reason,a.id(),db.now(),t,id));
            actions.log(a,"MEMBER_CHANGE",id,"完成复核","不改变已有授权及回执",reason);
            return Row.id(id);
        });
    }
}
