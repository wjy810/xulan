package cn.xulan.delivery;

import cn.xulan.core.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

/** B10-04 and B11-02. Apply the org boundary to the source rows before any aggregation. */
@Service
public class Lifecycle {
    private final Db db;
    private final Actions actions;
    private final BatchAccess batchAccess;
    public Lifecycle(Db db,Actions actions,BatchAccess batchAccess){this.db=db;this.actions=actions;this.batchAccess=batchAccess;}
    private static final String JOINS="""
        LEFT JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id
        LEFT JOIN member m ON m.tenant_id=d.tenant_id AND m.id=d.member_id
        LEFT JOIN batch_member bm ON bm.tenant_id=d.tenant_id AND bm.batch_id=d.batch_id AND bm.member_id=d.member_id
        LEFT JOIN revision v ON v.tenant_id=d.tenant_id AND v.id=d.revision_id
        LEFT JOIN dictionary device ON device.tenant_id=d.tenant_id AND device.id=d.device_id
        LEFT JOIN receipt rc ON rc.tenant_id=d.tenant_id AND rc.delivery_id=d.id
        """;
    private static final String RECALL="""
        FROM recall r JOIN asset x ON x.tenant_id=r.tenant_id AND x.id=r.asset_id
        JOIN member oper ON oper.tenant_id=r.tenant_id AND oper.id=r.actor_id
        LEFT JOIN recall_line l ON l.tenant_id=r.tenant_id AND l.recall_id=r.id
        LEFT JOIN delivery d ON d.tenant_id=l.tenant_id AND d.id=l.delivery_id
        LEFT JOIN notice n ON n.tenant_id=l.tenant_id AND n.id=l.notice_id
        LEFT JOIN access_grant g ON g.tenant_id=l.tenant_id AND g.delivery_id=l.delivery_id
        LEFT JOIN upload u ON u.tenant_id=d.tenant_id AND u.id=d.file_id
        LEFT JOIN inbox_detail di ON di.tenant_id=d.tenant_id AND di.delivery_id=d.id
        """+JOINS+"""
        LEFT JOIN member contact ON contact.tenant_id=b.tenant_id AND contact.id=b.responsible_id
        WHERE r.tenant_id=? AND r.executed_at IS NOT NULL AND
        """;
    private static String within(String column,Set<Long> allowed,List<Object> args) {
        if(allowed.contains(0L))return "TRUE";
        if(allowed.isEmpty())return "FALSE";
        args.addAll(allowed);
        return column+" IN "+Db.marks(allowed);
    }
    private static String scope(Actor a,List<Object> args) {
        allow(a.has("track")||a.has("author")||a.has("distribute"));
        args.add(a.id());
        String own="x.owner_id=? AND "+within("x.department_id",a.scope("author"),args);
        var track=a.scope("track");
        var send=a.scope("distribute");
        String supervised=within("m.department_id",track,args)+" AND "+within("bm.department_id",track,args);
        String managed=within("x.department_id",send,args)+" AND "+within("m.department_id",send,args)
            +" AND "+within("bm.department_id",send,args);
        return " (("+own+") OR (d.id IS NOT NULL AND (("+supervised+") OR ("+managed+")))) ";
    }
    private static boolean owner(Actor a,Row r){
        return r.n("ownerId")==a.id()&&a.can("author",r.n("assetDepartment"));
    }
    private static boolean batch(Actor a,Row r){
        return a.scope("distribute").contains(0L) || a.scope("track").contains(0L) ||
            a.can("track",r.n("departmentId")) && a.can("track",r.n("snapshotDepartment")) ||
            a.id()==r.n("creatorId") && a.can("distribute",r.n("assetDepartment"));
    }
    @SuppressWarnings("unchecked")
    private static List<Row> items(Row page) {return (List<Row>)page.get("items");}

    private Row summaries(Actor a,String q,Long batchId,Long recallId,int page,int size) {
        var args=new ArrayList<Object>(List.of(a.tenant()));
        String base=RECALL+scope(a,args);
        if(recallId!=null){base+=" AND r.id=?";args.add(recallId);}
        if(batchId!=null){base+=" AND d.batch_id=?";args.add(batchId);}
        if(!q.isBlank()) {
            base+=" AND (x.title LIKE ? OR x.code LIKE ? OR r.reason LIKE ? OR b.code LIKE ? OR oper.name LIKE ?)";
            for(int i=0;i<5;i++)args.add(Db.like(q));
        }
        String from="""
            FROM (SELECT r.id,r.type,r.asset_id,x.title asset_title,x.owner_id,x.department_id asset_department,
               oper.name actor,r.reason,r.executed_at,COUNT(d.id) AS count,
               COUNT(DISTINCT IF(l.downloaded=1,di.inbox_id,NULL)) downloaded,
               COUNT(DISTINCT IF(n.status='FAILED',n.id,NULL)) notice_failed,
               COUNT(DISTINCT IF(n.status='PENDING',n.id,NULL)) notice_pending,
               COALESCE(SUM((SELECT COUNT(*) FROM issue c WHERE c.tenant_id=r.tenant_id AND c.recall_id=r.id
                 AND c.delivery_id=d.id AND c.status IN ('OPEN','PROCESSING'))),0) open_issues
            """+base
            +" GROUP BY r.id,x.id,oper.id) summary";
        Row result=db.page("*",from,"executed_at DESC,id DESC",args,page,size);
        for(Row row:items(result)){
            boolean limited=!owner(a,row)&&!a.scope("track").contains(0L)&&!a.scope("distribute").contains(0L);
            row.with("scoped",limited||batchId!=null).without("ownerId","assetDepartment");
        }
        return result;
    }
    public Row recalls(Actor a,String q,Long batchId,int page,int size) {
        return summaries(a,q,batchId,null,page,size);
    }
    public Row recall(Actor a,long id,int page,int size){
        var summaries=items(summaries(a,"",null,id,1,1));
        if(summaries.isEmpty())throw missing();
        var args=new ArrayList<Object>(List.of(a.tenant()));
        String from=RECALL+scope(a,args)+" AND r.id=? AND d.id IS NOT NULL";
        args.add(id);
        Row lines=db.page("""
            d.id,d.batch_id,b.code batch_code,b.creator_id,m.employee_no,m.name,m.department_id,
            bm.department_id snapshot_department,x.owner_id,x.department_id asset_department,
            COALESCE(device.name,'通用资料') device,v.number revision_no,d.language,u.name file_name,
            COALESCE(g.status,'NONE') access,COALESCE(n.status,'NONE') notice,l.downloaded,rc.signed_at,
            contact.name responsible
            """,from,"d.id",args,page,size);
        var ids=items(lines).stream().map(Row::id).toList();
        if(!ids.isEmpty()){
            var values=new ArrayList<Object>(List.of(a.tenant(),id));values.addAll(ids);
            var byLine=db.all("""
                SELECT id,delivery_id,type,status,version,assignee_id,resolution FROM issue WHERE tenant_id=? AND recall_id=? AND delivery_id IN
                """+Db.marks(ids)+" ORDER BY id",values.toArray()).stream().collect(Collectors.groupingBy(c->c.n("deliveryId")));
            for(Row line:items(lines)) {
                boolean resolve=owner(a,line)||a.can("track",line.n("departmentId"))&&a.can("track",line.n("snapshotDepartment"));
                List<Row> issues=byLine.getOrDefault(line.id(),List.of());
                issues.forEach(c->c.with("canResolve",resolve&&c.is("status","OPEN","PROCESSING")
                    &&(c.get("assigneeId")==null||a.id()==c.n("assigneeId"))).without("deliveryId","assigneeId"));
                line.with("issues",issues,"canRetry",line.is("notice","FAILED"),"canViewBatch",batch(a,line))
                    .without("departmentId","snapshotDepartment","ownerId","assetDepartment","creatorId");
            }
        }
        return summaries.getFirst().with("lines",lines);
    }
    public static void requireLine(Db db,Actor a,long id,long delivery) {
        var args=new ArrayList<Object>(List.of(a.tenant()));
        String from=RECALL+scope(a,args)+" AND r.id=? AND d.id=?";
        args.add(id);args.add(delivery);
        allow(db.count("SELECT COUNT(*) "+from,args.toArray())==1);
    }

    public Row retry(Actor a,long id,long delivery){
        return actions.run(a,"recall.retry."+id+"."+delivery,delivery,()->{
            var args=new ArrayList<Object>(List.of(a.tenant()));
            String from=RECALL+scope(a,args)+" AND r.id=? AND d.id=? FOR UPDATE";
            args.add(id);args.add(delivery);
            Row row=db.one("SELECT n.id,n.status,d.batch_id "+from,args.toArray());
            check(row.is("status","FAILED"),"只有未送达的处置通知可以重试");
            actions.retryNotice(a.tenant(),row.id());
            actions.log(a,"BATCH",row.n("batchId"),"重试处置通知","撤回 "+id+" · 明细 "+delivery,null);
            return Row.id(row.id());
        });
    }

    public Row expiring(Actor a,String q,String status,int days,int page,int size) {
        check(List.of("UPCOMING","EXPIRED").contains(status),"请选择到期状态");
        check(days>=1&&days<=365,"查询区间应在 1 至 365 天内");
        var args=new ArrayList<Object>(List.of(db.now(),a.tenant()));
        String base="""
            FROM delivery d JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
            JOIN asset x ON x.tenant_id=d.tenant_id AND x.id=d.asset_id
            """+JOINS+"""
            LEFT JOIN revision_scope s ON s.tenant_id=d.tenant_id AND s.asset_id=d.asset_id AND s.device_id=d.device_id
            LEFT JOIN revision successor ON successor.tenant_id=s.tenant_id AND successor.id=s.revision_id
              AND successor.id<>d.revision_id AND (successor.ends_at IS NULL OR successor.ends_at>?)
            WHERE d.tenant_id=? AND g.ends_at IS NOT NULL AND
            """+scope(a,args);
        Instant now=db.now();
        if(status.equals("UPCOMING")) {
            base+=" AND g.status='ACTIVE' AND g.ends_at>? AND g.ends_at<=?";
            args.add(now);args.add(now.plus(Duration.ofDays(days)));
        } else {
            base+=" AND g.status IN ('ACTIVE','EXPIRED') AND g.ends_at<=?";
            args.add(now);
        }
        if(!q.isBlank()){
            base+=" AND (x.title LIKE ? OR x.code LIKE ? OR b.code LIKE ? OR device.name LIKE ?)";
            for(int i=0;i<4;i++)args.add(Db.like(q));
        }
        String from="""
            FROM (SELECT MIN(d.id) id,b.code batch_code,b.id batch_id,b.creator_id,x.id asset_id,x.title asset_title,
              x.owner_id,x.department_id asset_department,v.number revision_no,v.id revision_id,
              COALESCE(device.name,'通用资料') device,d.language,g.ends_at,v.ends_at revision_ends_at,
              COUNT(DISTINCT d.member_id) people,COUNT(DISTINCT IF(d.required=1 AND rc.id IS NULL,d.member_id,NULL)) AS unsigned_count,
              successor.number successor_no
            """+base+" GROUP BY b.id,x.id,v.id,d.device_id,device.id,d.language,g.ends_at,successor.id) expiring";
        Row result=db.page("*",from,status.equals("UPCOMING")?"ends_at,id":"ends_at DESC,id DESC",args,page,size);
        var batchIds=items(result).stream().map(r->r.n("batchId")).distinct().toList();
        var visible=new HashSet<Long>();
        if(!batchIds.isEmpty()){
            var lookup=new ArrayList<Object>(List.of(a.tenant()));lookup.addAll(batchIds);
            String filter=batchAccess.visible(a,lookup);
            db.all("SELECT b.id "+BatchAccess.FROM+" WHERE b.tenant_id=? AND b.id IN "+Db.marks(batchIds)+" AND "+filter,
                lookup.toArray()).forEach(b->visible.add(b.id()));
        }
        for(Row r:items(result)){
            boolean view=visible.contains(r.n("batchId"));
            boolean manage=a.can("distribute",r.n("assetDepartment"));
            r.with("canViewBatch",view,"canViewAsset",owner(a,r)||manage,"canManage",view&&manage,
                "unsigned",r.n("unsignedCount")).without("ownerId","assetDepartment","creatorId","unsignedCount");
        }
        return result;
    }
}
