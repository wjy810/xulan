package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;

import static cn.xulan.core.Failure.*;

@Service
public class IssueHandling {
    public record Input(Long version,String reason,Long assigneeId,Instant dueAt) {}
    private final Db db;
    private final Actions actions;
    private final Access access;

    public IssueHandling(Db db,Actions actions,Access access) {
        this.db=db;this.actions=actions;this.access=access;
    }

    private Row ticket(Actor a,long id,boolean lock) {
        Row c=db.one("""
            SELECT i.id,i.batch_id,i.member_id,i.inbox_id,i.recall_id,i.status,i.version,i.assignee_id,i.due_at,
              m.department_id,bm.department_id original_department,x.owner_id,x.department_id asset_department
            FROM issue i
            JOIN member m ON m.tenant_id=i.tenant_id AND m.id=i.member_id
            JOIN distribution_batch b ON b.tenant_id=i.tenant_id AND b.id=i.batch_id
            JOIN revision r ON r.tenant_id=b.tenant_id AND r.id=b.revision_id
            JOIN asset x ON x.tenant_id=b.tenant_id AND x.id=r.asset_id
            LEFT JOIN batch_member bm ON bm.tenant_id=i.tenant_id AND bm.batch_id=i.batch_id AND bm.member_id=i.member_id
            WHERE i.tenant_id=? AND i.id=?
            """+(lock?" FOR UPDATE":""),a.tenant(),id);
        allow(eligible(a,c));
        return c;
    }

    private boolean eligible(Actor a,Row c) {
        return owns(a,c)||BatchAccess.tracksRecipient(db,a,c.n("batchId"),c.n("memberId"),c.n("departmentId"));
    }
    private static boolean owns(Actor a,Row c) {
        return a.id()==c.n("ownerId")&&a.can("author",c.n("assetDepartment"));
    }
    private Actor handler(Actor a,Long target,Row c) {
        if(target==null)return null;
        Actor candidate;
        try {candidate=access.actor(a.tenant(),target,a.request(),"");}
        catch(Failure ex) {if(ex.status==401)return null;throw ex;}
        return eligible(candidate,c)?candidate:null;
    }
    private boolean mayAssign(Actor a,Row c) {
        return c.is("status","OPEN")||c.is("status","PROCESSING")&&(
            c.n("assigneeId")==a.id()||owns(a,c)||handler(a,c.nullable("assigneeId"),c)==null);
    }
    private List<Row> candidates(long t,Row c) {
        return db.all(Access.ROLE_SCOPE_CTE+"""
            SELECT m.id,m.name,m.employee_no FROM grants_by_dept g
            JOIN member m ON m.tenant_id=? AND m.id=g.member_id
            JOIN app_role rl ON rl.tenant_id=m.tenant_id AND rl.id=g.role_id
            GROUP BY m.id,m.name,m.employee_no
            HAVING (MAX(g.scope_id IN (0,?) AND JSON_CONTAINS(rl.permissions,JSON_QUOTE('track')))
                AND MAX(g.scope_id IN (0,?) AND JSON_CONTAINS(rl.permissions,JSON_QUOTE('track'))))
              OR (m.id=? AND MAX(g.scope_id IN (0,?) AND JSON_CONTAINS(rl.permissions,JSON_QUOTE('author'))))
            ORDER BY m.name,m.id
            """,t,db.now(),t,t,c.get("originalDepartment"),c.n("departmentId"),c.n("ownerId"),c.n("assetDepartment"));
    }
    public Row details(Actor a,long id) {
        Row c=ticket(a,id,false);
        boolean mayAssign=mayAssign(a,c);
        return Row.id(id).with("version",c.n("version"),"status",c.s("status"),"canTransfer",mayAssign,
            "candidates",mayAssign?candidates(a.tenant(),c):List.of(),"events",actions.events(a,"ISSUE",id));
    }

    public Row process(Actor a,long id,String action,Input in) {
        // Older clients can still recover a committed result, but cannot submit a new unversioned decision.
        boolean legacy=action.equals("resolve")&&in.version==null&&in.assigneeId==null&&in.dueAt==null;
        return actions.run(a,"issue."+action+"."+id,legacy?in.reason:in,()->{
            long t=a.tenant();
            Row c=ticket(a,id,true);
            String reason=required(in.reason,500,"处理说明");
            long version=c.n("version");
            if(in.version==null||in.version!=version)throw stale();
            String next,label;
            String detail="批次 "+c.n("batchId")+" · 工单 "+id+" · "+c.s("status");
            var now=db.now();
            switch(action) {
                case "accept","transfer" -> {
                    boolean accept=action.equals("accept");
                    check(c.is("status","OPEN")||!accept&&c.is("status","PROCESSING"),"当前状态不能受理或转交");
                    allow(mayAssign(a,c));
                    check(!accept||in.assigneeId==null||in.assigneeId==a.id(),"只能本人受理");
                    Actor target=accept?a:handler(a,in.assigneeId,c);
                    check(target!=null,"请选有权处理此工单的在岗成员");
                    check(c.n("assigneeId")!=target.id(),"请选择其他处理人");
                    check(in.dueAt!=null&&in.dueAt.isAfter(now)&&in.dueAt.isBefore(Instant.parse("9999-12-31T00:00:00Z")),
                        "请填写未来的处理期限");
                    changed(db.update("""
                        UPDATE issue SET status='PROCESSING',assignee_id=?,assigned_at=?,due_at=?,version=version+1
                        WHERE tenant_id=? AND id=? AND version=? AND status IN ('OPEN','PROCESSING')
                        """,target.id(),now,in.dueAt,t,id,version));
                    next="PROCESSING";label=accept?"受理工单":"转交工单";
                    detail+=" → "+next+" · "+(c.get("assigneeId")==null?"待分配":"#"+c.n("assigneeId"))
                        +" → "+target.name()+" #"+target.id()+" · 处理期限 "+in.dueAt;
                    if(target.id()!=a.id())actions.notify(t,target.id(),"有工单待处理","请核查工单 #"+id+" 并按期反馈",
                        "/distribution/issues?issue="+id,"assign:"+id+":"+version);
                }
                case "resolve" -> {
                    check(c.is("status","OPEN","PROCESSING"),"仅未解决的工单可填写结果");
                    allow(c.get("assigneeId")==null||c.n("assigneeId")==a.id());
                    changed(db.update("""
                        UPDATE issue SET status='RESOLVED',resolution=?,resolved_by=?,resolved_at=?,
                          assignee_id=COALESCE(assignee_id,?),assigned_at=COALESCE(assigned_at,?),version=version+1
                        WHERE tenant_id=? AND id=? AND version=? AND status IN ('OPEN','PROCESSING')
                        """,reason,a.id(),now,a.id(),now,t,id,version));
                    next="RESOLVED";label="解决工单";detail+=" → "+next;
                    if(c.get("recallId")==null)actions.notify(t,c.n("memberId"),"资料问题已有处理结果",reason,
                        c.get("inboxId")==null?"/my/assets":"/inbox/"+c.n("inboxId")+"/read","resolve:"+id);
                }
                case "close" -> {
                    check(c.is("status","RESOLVED"),"请先记录处理结果，再关闭工单");
                    changed(db.update("""
                        UPDATE issue SET status='CLOSED',close_reason=?,closed_by=?,closed_at=?,version=version+1
                        WHERE tenant_id=? AND id=? AND version=? AND status='RESOLVED'
                        """,reason,a.id(),now,t,id,version));
                    next="CLOSED";label="关闭工单";detail+=" → "+next;
                }
                default -> throw bad("不支持的工单操作");
            }
            actions.log(a,"ISSUE",id,label,detail,reason);
            actions.log(a,"BATCH",c.n("batchId"),label,"工单 "+id+" · "+next+" · 未改变授权或回执",null);
            return Row.id(id).with("status",next,"version",version+1);
        });
    }
}
