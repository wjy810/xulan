package cn.xulan.review;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import cn.xulan.identity.AssignmentOptions;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;
import static cn.xulan.review.ApprovalAccess.*;
@Service
public class Approvals {
    private final Db db;
    private final Access access;
    private final Actions actions;
    private final AssignmentOptions assignments;
    private final ApprovalAccess visibility;
    public Approvals(Db db,Access access,Actions actions,AssignmentOptions assignments,ApprovalAccess visibility) {
        this.db=db;this.access=access;this.actions=actions;this.assignments=assignments;
        this.visibility=visibility;
    }
    public Actor eligible(Actor sender,long reviewer,String type,long assetId) {
        long department=db.count("SELECT department_id FROM asset WHERE tenant_id=? AND id=?",sender.tenant(),assetId);
        return access.assignee(sender,reviewer,permission(type),department);
    }
    public long open(Actor a,String type,long target,long assetId,long revisionId,long reviewer,String title,String note,Row snapshot) {
        check(a.id()!=reviewer,"提交人不能审批自己的申请");
        eligible(a,reviewer,type,assetId);
        long tenant=a.tenant();
        Row last=db.find("""
            SELECT id,round,status FROM approval WHERE tenant_id=? AND type=? AND target_id=? ORDER BY round DESC LIMIT 1 FOR UPDATE
            """,tenant,type,target);
        if(last!=null && last.is("status","PENDING")) throw conflict("PENDING_REVIEW","该事项已有待处理的审批");
        long id=db.insert("""
            INSERT INTO approval(tenant_id,type,target_id,asset_id,revision_id,title,applicant_id,reviewer_id,round,note,snapshot,created_at)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
            """,tenant,type,target,assetId,revisionId,title,a.id(),reviewer,last==null?1:last.n("round")+1,
            limited(note,1000,"提交说明"),db.json(snapshot),db.now());
        actions.notify(tenant,reviewer,"新的审批任务","请核对提交内容和影响范围","/approvals/"+id,"approval:"+id);
        actions.log(a,"APPROVAL",id,"提交审批",type+" · "+target+" → "+reviewer,null);
        return id;
    }
    private static final String FIELDS="""
        p.id,p.type,p.title,p.target_id,p.asset_id,p.revision_id,p.applicant_id,app.name applicant,p.reviewer_id,
        rev.name reviewer,p.status,p.round,p.note,p.opinion,p.created_at,p.decided_at
        """;
    private static final String FROM="""
        FROM approval p JOIN member app ON app.tenant_id=p.tenant_id AND app.id=p.applicant_id
        JOIN member rev ON rev.tenant_id=p.tenant_id AND rev.id=p.reviewer_id
        JOIN asset x ON x.tenant_id=p.tenant_id AND x.id=p.asset_id
        """;
    public Row list(Actor a,String tab,String q,int page,int size) {
        if(tab.equals("reassign"))return unstaffed(a,q,null,page,size);
        return decisions(a,tab,q).page(db,"p.id DESC",page,size);
    }
    public Db.Selection pending(Actor a) { return decisions(a,"pending",""); }
    private Db.Selection decisions(Actor a,String tab,String q) {
        var args=new ArrayList<Object>();
        args.add(a.tenant());args.add(Db.like(q));args.add(a.id());
        String where=FROM+" WHERE p.tenant_id=? AND p.title LIKE ? AND ";
        boolean applicant=tab.equals("mine");
        if(applicant) where+="p.applicant_id=?";
        else where+="p.reviewer_id=? AND p.status"+(tab.equals("done")?"<>":"=")+"'PENDING'";
        where+=" AND (false";
        for(String type:List.of("SOURCE","TRANSLATION","BATCH","SUPPLEMENT")) {
            Set<Long> scope=a.scope(applicant?applicantPermission(type):permission(type));
            if(scope.isEmpty())continue;
            where+=" OR (p.type=?";args.add(type);
            if(applicant&&type.equals("SOURCE"))where+=" AND x.owner_id=p.applicant_id";
            if(applicant&&type.equals("TRANSLATION"))where+=" AND EXISTS(SELECT 1 FROM translation tr WHERE tr.tenant_id=p.tenant_id AND tr.id=p.target_id AND tr.translator_id=p.applicant_id)";
            if(!scope.contains(0L)) {
                where+=" AND x.department_id IN "+Db.marks(scope);args.addAll(scope);
                if(type.equals("BATCH")||type.equals("SUPPLEMENT")) {
                    where+=" AND NOT EXISTS (SELECT 1 FROM JSON_TABLE(p.snapshot,'$.rows[*]' COLUMNS(mid BIGINT PATH '$.memberId',dep BIGINT PATH '$.departmentId')) line "+
                        "LEFT JOIN member current_m ON current_m.tenant_id=p.tenant_id AND current_m.id=line.mid "+
                        "WHERE current_m.id IS NULL OR line.dep NOT IN "+Db.marks(scope)+" OR current_m.department_id NOT IN "+Db.marks(scope)+")";
                    args.addAll(scope);args.addAll(scope);
                }
            }
            where+=")";
        }
        return new Db.Selection(FIELDS,where+")",args);
    }
    // Administrators can route an orphaned decision without acquiring the title, body,
    // comments, recipient snapshot or file references of the underlying document.
    private Row unstaffed(Actor a,String q,Long id,int page,int size) {
        a.require("admin",0);
        var args=new ArrayList<Object>(List.of(a.tenant(),db.now(),a.tenant(),a.tenant(),a.tenant(),
            a.tenant(),a.tenant(),Db.like(q),Db.like(q),Db.like(q)));
        String from=" FROM ("+Access.ROLE_SCOPE_CTE+"""
              , need AS (
                SELECT p.id,p.reviewer_id,x.department_id,
                  CASE p.type WHEN 'SOURCE' THEN 'review' WHEN 'TRANSLATION' THEN 'proofread' ELSE 'approve' END permission
                FROM approval p JOIN asset x ON x.tenant_id=p.tenant_id AND x.id=p.asset_id
                WHERE p.tenant_id=? AND p.status='PENDING'
                UNION ALL
                SELECT p.id,p.reviewer_id,j.dept,'approve' FROM approval p
                JOIN JSON_TABLE(p.snapshot,'$.rows[*]' COLUMNS(dept BIGINT PATH '$.departmentId')) j
                WHERE p.tenant_id=? AND p.status='PENDING' AND p.type IN ('BATCH','SUPPLEMENT')
                UNION ALL
                SELECT p.id,p.reviewer_id,m.department_id,'approve' FROM approval p
                JOIN JSON_TABLE(p.snapshot,'$.rows[*]' COLUMNS(mid BIGINT PATH '$.memberId')) j
                LEFT JOIN member m ON m.tenant_id=p.tenant_id AND m.id=j.mid
                WHERE p.tenant_id=? AND p.status='PENDING' AND p.type IN ('BATCH','SUPPLEMENT')
              )
              SELECT p.id,p.type,CONCAT('审批单 #',p.id) title,p.applicant_id,app.name applicant,
                p.reviewer_id,rev.name reviewer,p.status,p.round,p.created_at,1 assignment_only
            """+FROM+"""
              WHERE p.tenant_id=? AND p.status='PENDING' AND (app.name LIKE ? OR rev.name LIKE ? OR CAST(p.id AS CHAR) LIKE ?)
                AND (rev.status<>'ACTIVE' OR rev.employed=0 OR EXISTS (
                    SELECT 1 FROM need n WHERE n.id=p.id AND NOT EXISTS (
                      SELECT 1 FROM grants_by_dept g JOIN app_role rl ON rl.tenant_id=p.tenant_id AND rl.id=g.role_id
                      WHERE g.member_id=n.reviewer_id AND g.scope_id IN (0,n.department_id)
                        AND JSON_CONTAINS(rl.permissions,JSON_QUOTE(n.permission)))))
            ) assignments
            """;
        if(id!=null){from+=" WHERE id=?";args.add(id);}
        Row result=db.page("*",from,"id DESC",args,page,size);
        for(Object item:(List<?>)result.get("items"))((Row)item).put("assignmentOnly",true);
        return result;
    }

    public void requireApplicant(Actor a,Row p,Row snapshot) {
        visibility.requireApplicant(a,p,snapshot);
    }
    public Row detail(Actor a,long id) {
        Row r=db.one("SELECT "+FIELDS+",p.snapshot "+FROM+" WHERE p.tenant_id=? AND p.id=?",a.tenant(),id);
        Row snap=db.parse(r.s("snapshot"),Row.class);
        if(a.can("admin",0)&&r.is("status","PENDING")&&a.id()!=r.n("applicantId")&&a.id()!=r.n("reviewerId")) {
            allow(unstaffed(a,"",id,1,1).n("total")==1);
            return r.only("id","type","reviewerId","applicantId","applicant","reviewer","status","round","createdAt")
                .with("title","审批单 #"+id,"assignmentOnly",true,"replacements",replacements(a,r,snap));
        }
        visibility.requireParticipant(a,r,snap);
        if(r.is("status","PENDING") && (a.id()==r.n("applicantId") || a.has("admin"))) {
            if(!r.is("type","TRANSLATION")||a.can("admin",0)) r.put("replacements",replacements(a,r,snap));
        }
        var history=db.all("""
            SELECT p.id,p.round,p.status,p.opinion,p.decided_at,p.created_at,m.name reviewer
            FROM approval p JOIN member m ON m.tenant_id=p.tenant_id AND m.id=p.reviewer_id
            WHERE p.tenant_id=? AND p.target_id=? AND p.type=? AND (p.reviewer_id=? OR p.applicant_id=?)
            ORDER BY p.round DESC
            """,a.tenant(),r.n("targetId"),r.s("type"),a.id(),a.id());
        return r.with("snapshot",snap,"history",history,"events",actions.events(a,"APPROVAL",id));
    }
    private List<Row> replacements(Actor a,Row r,Row snap) {
        long dept=db.count("SELECT department_id FROM asset WHERE tenant_id=? AND id=?",a.tenant(),r.n("assetId"));
        List<Row> lines=r.is("type","BATCH","SUPPLEMENT")?db.rows(db.json(snap.get("rows"))):List.of();
        return assignments.reviewers(a.tenant(),permission(r.s("type")),dept,lines,
            Set.of(r.n("applicantId"),r.n("reviewerId")));
    }
    public void requireScope(Actor a,String permission,Row snapshot) {
        visibility.requireScope(a,permission,snapshot);
    }
    public void reassign(Actor a,Row p,long reviewer,Long previousReviewer,String reason) {
        if(a.id()==p.n("applicantId")) {
            requireApplicant(a,p,db.parse(p.s("snapshot"),Row.class));
            allow(!p.is("type","TRANSLATION")||a.can("admin",0));
        } else {
            allow(a.can("admin",0)&&unstaffed(a,"",p.id(),1,1).n("total")==1);
            check(previousReviewer!=null,"请先核对原审批人");
        }
        if(previousReviewer!=null&&previousReviewer!=p.n("reviewerId"))throw stale();
        check(reviewer!=p.n("applicantId") && reviewer!=p.n("reviewerId"),"请选择其他有资格的审批人");
        Actor next=eligible(a,reviewer,p.s("type"),p.n("assetId"));
        if(p.is("type","BATCH","SUPPLEMENT")) requireScope(next,"approve",db.parse(p.s("snapshot"),Row.class));
        changed(db.update("UPDATE approval SET reviewer_id=? WHERE tenant_id=? AND id=? AND status='PENDING'",reviewer,a.tenant(),p.id()));
        if(p.is("type","TRANSLATION")) changed(db.update("UPDATE translation SET proofreader_id=?,version=version+1 WHERE tenant_id=? AND id=?",reviewer,a.tenant(),p.n("targetId")));
        actions.log(a,"APPROVAL",p.id(),"改派审批",p.n("reviewerId")+" → "+reviewer,reason);
        actions.notify(a.tenant(),reviewer,"待审批任务改派","请核对申请内容","/approvals/"+p.id(),"reassign:"+p.id()+":"+a.request());
    }
}
