package cn.xulan.workspace;

import cn.xulan.core.*;
import cn.xulan.delivery.*;
import cn.xulan.review.Approvals;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** B08. Apply each domain's permissions before counting, ordering or slicing tasks. */
@Component
public class TaskQueue {
    private final Db db;
    private final InboxQuery inbox;
    private final Approvals approvals;
    private final Casework cases;
    private final BatchAccess batches;

    public TaskQueue(Db db,InboxQuery inbox,Approvals approvals,Casework cases,BatchAccess batches) {
        this.db=db;this.inbox=inbox;this.approvals=approvals;this.cases=cases;this.batches=batches;
    }

    private static final String ORDER=" ORDER BY due_at IS NULL,due_at,created_at DESC,id DESC";
    private record Source(String type,int lane,Db.Selection selection,String title,String detail,String path,
                          String due,String created) {
        String count() {
            return "SELECT '"+type+"' kind,COUNT(*) qty FROM ("+selection.sql()+") src";
        }
        String query() {
            return "SELECT src.id*10+"+lane+" id,'"+type+"' type,"+title+" title,"+detail+" detail,"+
                path+" path,"+due+" due_at,"+created+" created_at FROM ("+selection.sql()+") src";
        }
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Row read(Actor a,int page,int size,boolean paged) {
        int p=Math.min(1000000,Math.max(1,page)),s=Math.max(1,Math.min(size,100));
        int offset=(p-1)*s;
        var sources=sources(a);
        var counts=new ArrayList<String>();
        var select=new ArrayList<String>();
        var args=new ArrayList<Object>();
        var details=new ArrayList<Object>();
        for(Source source:sources) {
            counts.add(source.count());
            args.addAll(source.selection.args());
            details.addAll(source.selection.args());
            if(paged) {
                // At most offset+size rows from any source can enter this page.
                select.add("("+source.query()+ORDER+" LIMIT ?)");
                details.add(offset+s);
            } else select.add(source.query());
        }
        Row totals=new Row();
        long total=0;
        for(Row r:db.all(String.join(" UNION ALL ",counts),args.toArray())) {
            totals.put(r.s("kind"),r.n("qty"));
            total+=r.n("qty");
        }
        String query="SELECT * FROM ("+String.join(" UNION ALL ",select)+") tasks"+ORDER;
        if(paged) { query+=" LIMIT ? OFFSET ?";details.add(s);details.add(offset); }
        var rows=total>offset?db.all(query,details.toArray()):List.of();
        return Row.of("items",rows,"total",total,"page",p,"size",s,"counts",totals);
    }

    private List<Source> sources(Actor a) {
        var sources=new ArrayList<Source>();
        sources.add(new Source("SIGN",3,inbox.pending(a),"src.title",
            "CONCAT('待签收 · ',src.device,' · V',src.revision_no,' · ',src.language)",
            "CONCAT('/inbox/',src.id,'/read')","src.due_at","src.delivered_at"));
        if(a.has("review")||a.has("approve")||a.has("proofread")) {
            sources.add(new Source("APPROVAL",1,approvals.pending(a),"src.title",
                "CONCAT('待审批 · ',src.applicant,' · 第 ',src.round,' 轮')",
                "CONCAT('/approvals/',src.id)","NULL","src.created_at"));
        }
        if(a.has("translate")) {
            var args=new ArrayList<Object>(List.of(a.tenant(),a.id()));
            var sql=new StringBuilder("""
                FROM translation tr JOIN revision r ON r.tenant_id=tr.tenant_id AND r.id=tr.revision_id
                JOIN asset x ON x.tenant_id=r.tenant_id AND x.id=r.asset_id
                WHERE tr.tenant_id=? AND tr.translator_id=? AND tr.status IN ('OPEN','RETURNED')
                AND x.status='ACTIVE' AND r.status='APPROVED'
                """);
            cn.xulan.asset.AssetAccess.scope(a,"translate",sql,args);
            sources.add(new Source("TRANSLATION",2,new Db.Selection(
                "tr.id,tr.language,tr.status,tr.due_at,tr.created_at,x.title,r.number",sql.toString(),args),"src.title",
                "CONCAT(IF(src.status='OPEN','待翻译','修订译稿'),' · V',src.number,' · ',src.language)",
                "CONCAT('/translations?task=',src.id)","src.due_at","src.created_at"));
        }
        if(a.has("track")||a.has("author")) {
            sources.add(new Source("ISSUE",4,cases.open(a,false),"src.title",
                "CONCAT(IF(src.status='PROCESSING','处理中','待处理'),' · ',src.member,' · ',src.batch_code)","CONCAT('/distribution/issues?issue=',src.id)",
                "src.due_at","src.created_at"));
        }
        if(a.has("distribute")||a.has("track"))sources.add(batchTasks(a));
        if(a.has("author"))authorTasks(a,sources);
        if(a.has("org")) {
            sources.add(new Source("CHANGE",7,cases.open(a,true),"src.name",
                "CONCAT('变更复核 · ',src.reason)","'/distribution/changes'","NULL","src.created_at"));
        }
        return sources;
    }

    private Source batchTasks(Actor a) {
        var args=new ArrayList<Object>(List.of(a.tenant(),a.id(),a.id()));
        String from="""
            FROM distribution_batch b
            JOIN revision r ON r.tenant_id=b.tenant_id AND r.id=b.revision_id
            JOIN asset x ON x.tenant_id=b.tenant_id AND x.id=r.asset_id
            LEFT JOIN delivery d ON d.tenant_id=b.tenant_id AND d.batch_id=b.id AND d.status IN ('HELD','FAILED')
            LEFT JOIN member u ON u.tenant_id=d.tenant_id AND u.id=d.member_id
            LEFT JOIN batch_member frozen ON frozen.tenant_id=d.tenant_id AND frozen.batch_id=d.batch_id AND frozen.member_id=d.member_id
            WHERE b.tenant_id=? AND (b.creator_id=? OR b.responsible_id=?) AND b.followup='OPEN'
              AND b.status IN ('DRAFT','RESCHEDULE','PARTIAL')
            """+" AND "+batches.visible(a,args)+" AND (b.status<>'PARTIAL' OR (d.id IS NOT NULL AND "+
                BatchAccess.visibleLine(a,args,"frozen.department_id","u.department_id")+")) GROUP BY b.id";
        var selection=new Db.Selection("""
            b.id,b.title,b.status,b.code,b.created_at,b.starts_at,
            SUM(IF(d.status='HELD',1,0)) held,SUM(IF(d.status='FAILED',1,0)) failures
            """,from,args);
        return new Source("BATCH",5,selection,"src.title","""
            CONCAT(src.code,' · ',CASE src.status WHEN 'DRAFT' THEN '草稿待核对' WHEN 'RESCHEDULE' THEN '待重新排期'
                ELSE CONCAT('缺译 ',src.held,' 项 · 失败 ',src.failures,' 项') END)
            ""","CONCAT('/distribution/batches/',src.id)","src.starts_at","src.created_at");
    }

    private void authorTasks(Actor a,List<Source> sources) {
        var args=new ArrayList<Object>(List.of(a.tenant(),a.id()));
        var scope=new StringBuilder();
        cn.xulan.asset.AssetAccess.scope(a,"author",scope,args);
        var comments=new Db.Selection("c.id,c.asset_id,x.title,c.created_at,c.location","""
            FROM annotation c JOIN asset x ON x.tenant_id=c.tenant_id AND x.id=c.asset_id
            WHERE c.tenant_id=? AND x.owner_id=? AND x.status='ACTIVE' AND c.required=1 AND c.resolved=0
            """+scope,args);
        sources.add(new Source("COMMENT",8,comments,"src.title",
            "IF(COALESCE(TRIM(src.location),'')='','冻结前处理必改意见',CONCAT(src.location,' · 必改意见待处理'))",
            "CONCAT('/assets/',src.asset_id)","NULL","src.created_at"));
        var manuscripts=new Db.Selection("r.id,x.id asset_id,x.title,r.number,r.status,r.created_at","""
            FROM asset x JOIN revision r ON r.tenant_id=x.tenant_id AND r.asset_id=x.id
            WHERE x.tenant_id=? AND x.owner_id=? AND x.status='ACTIVE' AND r.status IN ('FROZEN','RETURNED')
              AND NOT EXISTS(SELECT 1 FROM revision child WHERE child.tenant_id=r.tenant_id AND child.parent_id=r.id)
            """+scope,args);
        sources.add(new Source("ASSET",6,manuscripts,"src.title",
            "CONCAT('V',src.number,IF(src.status='FROZEN',' · 冻结稿待送审',' · 退回待修订'))",
            "CONCAT('/assets/',src.asset_id)","NULL","src.created_at"));
        var reassignmentArgs=new ArrayList<Object>(List.of(a.tenant(),db.now(),a.tenant()));
        reassignmentArgs.addAll(args);
        var orphans=new Db.Selection("unassigned.*"," FROM ("+cn.xulan.identity.Access.ROLE_SCOPE_CTE+"""
            SELECT tr.id,x.title,tr.language,tr.due_at,tr.created_at
            FROM asset x JOIN revision r ON r.tenant_id=x.tenant_id AND r.asset_id=x.id
            JOIN translation tr ON tr.tenant_id=r.tenant_id AND tr.revision_id=r.id
            WHERE x.tenant_id=? AND x.owner_id=? AND x.status='ACTIVE' AND r.status='APPROVED'
              AND tr.status IN ('OPEN','RETURNED') AND (
                NOT EXISTS(SELECT 1 FROM grants_by_dept g JOIN app_role rl ON rl.tenant_id=x.tenant_id AND rl.id=g.role_id
                  WHERE g.member_id=tr.translator_id AND g.scope_id IN (0,x.department_id)
                    AND JSON_CONTAINS(rl.permissions,JSON_QUOTE('translate')))
                OR NOT EXISTS(SELECT 1 FROM grants_by_dept g JOIN app_role rl ON rl.tenant_id=x.tenant_id AND rl.id=g.role_id
                  WHERE g.member_id=tr.proofreader_id AND g.scope_id IN (0,x.department_id)
                    AND JSON_CONTAINS(rl.permissions,JSON_QUOTE('proofread'))))
            """+scope+") unassigned",reassignmentArgs);
        sources.add(new Source("REASSIGN",9,orphans,"src.title","CONCAT(src.language,' · 译员或校对人待改派')",
            "CONCAT('/translations?task=',src.id)","src.due_at","src.created_at"));
    }
}
