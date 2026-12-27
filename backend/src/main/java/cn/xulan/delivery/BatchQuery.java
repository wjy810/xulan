package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.identity.AssignmentOptions;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.xulan.core.Failure.*;

@Service
public class BatchQuery {
    public record Filter(Long departmentId,Long deviceId,String language,String unit,Instant deliveredFrom,Instant deliveredTo,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Long regionId,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Long jobId,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String receipt,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String notice,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String exception) {
        // Keep the six original fields, in order, for previously issued export commands.
        public Filter(Long departmentId,Long deviceId,String language,String unit,Instant deliveredFrom,Instant deliveredTo) {
            this(departmentId,deviceId,language,unit,deliveredFrom,deliveredTo,null,null,null,null,null);
        }
        public void validate() {
            check(unit==null||unit.isBlank()||unit.equals("obligations")||unit.equals("people"),"请选择人数或义务数");
            check(deliveredFrom==null||deliveredTo==null||deliveredFrom.isBefore(deliveredTo),"获发截止时间必须晚于开始时间");
            check((regionId==null||regionId>=0)&&(jobId==null||jobId>=0),"地区或岗位编号无效");
            BatchTracking.validate(this);
        }
        public boolean live() {
            return deliveredFrom!=null||deliveredTo!=null||hasStatus();
        }
        boolean hasStatus() {
            return present(receipt)||present(notice)||present(exception);
        }
        static boolean present(String value) {return value!=null&&!value.isBlank();}
        boolean filtered() {
            return departmentId!=null||deviceId!=null||regionId!=null||jobId!=null||present(language)||live();
        }
        public boolean matches(Row r) {
            return (departmentId==null||r.n("departmentId")==departmentId)
                && (regionId==null||r.n("regionId")==regionId)
                && (jobId==null||r.n("jobId")==jobId)
                && (deviceId==null||r.n("deviceId")==deviceId)
                && (language==null||language.isBlank()||r.is("language",language));
        }
        public boolean matchesTime(Row fact) {
            if(deliveredFrom==null&&deliveredTo==null)return true;
            if(fact==null||fact.get("deliveredAt")==null)return false;
            Instant at=fact.instant("deliveredAt");
            return (deliveredFrom==null||!at.isBefore(deliveredFrom))&&(deliveredTo==null||at.isBefore(deliveredTo));
        }
        public static Filter all(){return new Filter(null,null,"","obligations",null,null);}
    }
    private final Db db;
    private final BatchAccess access;
    private final Actions actions;
    private final ReleaseFiles releases;
    private final AssignmentOptions assignments;
    private final BatchOverview overview;
    private final Eligibility eligibility;
    public BatchQuery(Db db,BatchAccess access,Actions actions,ReleaseFiles releases,AssignmentOptions assignments,BatchOverview overview,Eligibility eligibility) {
        this.eligibility=eligibility;
        this.assignments=assignments;this.overview=overview;
        this.db=db;this.access=access;this.actions=actions;this.releases=releases;
    }
    private static final String DETAIL_SQL="""
        SELECT d.id,d.batch_id,d.preview_line,d.member_id,d.device_id,d.language,d.status delivery,d.reason delivery_reason,
          d.required,d.allow_download,d.file_id,d.file_hash sha256,d.translation_no,d.attempts,d.last_attempt_at,d.last_reminder,
          d.original_approval_id,d.approval_id delivery_approval_id,d.retry_after,d.transient_failures,
          d.delivered_at,d.due_at,d.change_review,COALESCE(n.status,'NONE') notice,n.sent_at,n.read_at,
          CASE WHEN g.status='ACTIVE' AND g.ends_at IS NOT NULL AND g.ends_at<=? THEN 'EXPIRED' ELSE COALESCE(g.status,'NONE') END AS access,
          g.reason access_reason,g.ended_at,g.ends_at,i.id inbox_id,i.opened_at,i.downloaded_at,rc.id receipt_id,rc.signed_at,
          u.name file_name,m.department_id current_department_id,m.language current_language,m.job_id current_job_id,
          tr.id translation_id,tr.status translation_status
        FROM delivery d JOIN member m ON m.tenant_id=d.tenant_id AND m.id=d.member_id
        JOIN batch_member bm ON bm.tenant_id=d.tenant_id AND bm.batch_id=d.batch_id AND bm.member_id=d.member_id
        LEFT JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
        LEFT JOIN inbox_detail di ON di.tenant_id=d.tenant_id AND di.delivery_id=d.id
        LEFT JOIN inbox_item i ON i.tenant_id=d.tenant_id AND i.id=di.inbox_id
        LEFT JOIN receipt rc ON rc.tenant_id=d.tenant_id AND rc.delivery_id=d.id
        LEFT JOIN notice n ON n.tenant_id=d.tenant_id AND n.id=i.notice_id
        LEFT JOIN upload u ON u.tenant_id=d.tenant_id AND u.id=d.file_id
        LEFT JOIN translation tr ON tr.tenant_id=d.tenant_id AND tr.revision_id=d.revision_id AND tr.language=d.language
        WHERE d.tenant_id=? AND d.batch_id=? AND
        """;
    private List<Row> deliveries(Actor a,long batch,Instant at) {
        var args=new ArrayList<Object>(List.of(at,a.tenant(),batch));
        String visible=BatchAccess.visibleLine(a,args,"bm.department_id","m.department_id");
        return db.all(DETAIL_SQL+visible+" ORDER BY d.id",args.toArray());
    }
    private static String key(Row row){return row.n("memberId")+":"+row.n("deviceId")+":"+row.s("language");}

    // Pair the frozen and the current department under the same action. Role scopes cannot be
    // combined to regain access to a recipient who has since moved to another department.
    private Map<Long,Long> reachable(Actor a) {
        var scope=new HashSet<>(a.scope("track"));scope.addAll(a.scope("distribute"));
        if(scope.contains(0L))return null;
        var args=new ArrayList<Object>(List.of(a.tenant()));args.addAll(scope);
        return db.all("SELECT id,department_id FROM member WHERE tenant_id=? AND department_id IN "+Db.marks(scope),args.toArray())
            .stream().collect(Collectors.toMap(Row::id,r->r.n("departmentId")));
    }
    private static boolean within(Actor a,String action,long frozen,long current) {
        return a.can(action,frozen)&&a.can(action,current);
    }
    private static boolean visible(Actor a,Row line,Map<Long,Long> reachable) {
        if(reachable==null)return true;
        Long current=reachable.get(line.n("memberId"));
        return current!=null&&(within(a,"track",line.n("departmentId"),current)||within(a,"distribute",line.n("departmentId"),current));
    }
    private List<Row> merge(Actor a,Row batch,List<Row> preview,List<Row> deliveries,Map<Long,Long> allowed,Instant at) {
        Map<String,Row> index=new HashMap<>();
        for(Row d:deliveries)index.put(key(d),d);
        var result=new ArrayList<Row>();
        boolean ongoing=batch.is("status","PARTIAL","DELIVERED","RUNNING")&&batch.is("followup","OPEN");
        boolean tracking=BatchAccess.tracking(batch);
        Rules rules=access.rules(batch);
        Row rev=releases.revision(a.tenant(),batch.n("revisionId"));
        var approved=eligibility.dispatchCheck(a.tenant(),batch.id(),rev);
        Map<String,Row> files=ongoing&&deliveries.stream().anyMatch(r->r.is("delivery","HELD"))
            ?releases.bindings(a.tenant(),rev):Map.of();
        for(Row row:preview) {
            if(!visible(a,row,allowed))continue;
            Row d=index.get(key(row));
            result.add(row);
            if(d==null) {
                row.with("canRetry",false,"canRecall",false,"canRemind",false,"canSupplement",false,"remindSkip","NOT_SENT");
                continue;
            }
            String previousReason=row.s("reason");
            row.putAll(d);
            if(!d.s("deliveryReason").isBlank()) row.with("selectionReason",previousReason,"reason",d.s("deliveryReason"));
            boolean manage=batch.yes("canManage");
            String skip=BatchTracking.remindSkip(row,tracking,within(a,"track",row.n("departmentId"),d.n("currentDepartmentId")),at);
            boolean supplement=manage&&ongoing&&d.is("delivery","HELD")&&files.get(d.s("language"))!=null
                && files.get(d.s("language")).n("fileId")!=0 && ReleaseFiles.enough(at,ReleaseFiles.end(rev,rules),rules);
            boolean retry=manage&&(ongoing&&d.is("delivery","FAILED")&&!d.yes("changeReview")&&
                approved.test(d.n("deliveryApprovalId"),d.n("currentDepartmentId"))||
                tracking&&d.is("notice","FAILED")&&d.is("access","ACTIVE"));
            if(supplement) row.with("proposedFile",files.get(d.s("language")));
            row.with("canRemind",skip==null,"remindSkip",skip,"canSupplement",supplement,"canRetry",retry,
                "canRecall",(manage||batch.yes("canDisable"))&&(d.is("access","ACTIVE")||d.is("delivery","HELD","PENDING","FAILED")));
        }
        return result;
    }
    private Row flatten(Row b,boolean limited) {
        Row out=db.parse(b.s("rules"),Row.class);
        if(limited) out.with("memberIds",List.of(),"excludeIds",List.of(),"departmentIds",List.of());
        out.putAll(b);
        return out.without("rules","tenantId","closedSnapshot","rowsJson","contextJson","blockers");
    }
    @Transactional(readOnly=true)
    @SuppressWarnings("unchecked")
    public Row list(Actor a,String q,String status,int page,int size) {
        allow(a.has("track")||a.has("distribute"));
        var args=new ArrayList<Object>(List.of(a.tenant(),Db.like(q),Db.like(q),Db.like(q),Db.like(q)));
        String from=BatchAccess.FROM+"""
            WHERE b.tenant_id=? AND (b.code LIKE ? OR b.title LIKE ? OR x.title LIKE ? OR m.name LIKE ?) AND
            """+access.visible(a,args);
        if(!status.isBlank()){from+=" AND b.status=?";args.add(status);}
        // A thousand-row snapshot may be larger than MySQL's sort buffer. Only sort primary
        // keys, then fetch the chosen page without asking the database to sort JSON blobs.
        Row pageResult=db.page("b.id",from,"b.updated_at DESC,b.id DESC",args,page,size);
        List<Row> list=(List<Row>)pageResult.get("items");
        if(list.isEmpty())return pageResult;
        var ids=list.stream().map(Row::id).toList();
        var values=new ArrayList<Object>(List.of(a.tenant()));
        values.addAll(ids);
        String sql="SELECT "+BatchAccess.SUMMARY+",v.static_stats,"+
            " EXISTS(SELECT 1 FROM delivery d WHERE d.tenant_id=b.tenant_id AND d.batch_id=b.id) has_deliveries "+
            BatchAccess.FROM+" LEFT JOIN impact_preview v ON v.tenant_id=b.tenant_id AND v.id=b.preview_id "+
            " WHERE b.tenant_id=? AND b.id IN "+Db.marks(ids)+" AND "+access.visible(a,values);
        var details=db.all(sql,values.toArray()).stream().collect(Collectors.toMap(Row::id,b->b));
        var batches=ids.stream().map(details::get).filter(Objects::nonNull).toList();
        overview.attach(a,batches,db.now());
        boolean scoped=!BatchOverview.global(a);
        return pageResult.with("items",batches.stream().map(b->flatten(b,scoped).with("scoped",scoped)).toList());
    }
    /** Read the same immutable preview; a stale tab must never page into a different plan. */
    @Transactional(readOnly=true)
    public Row preview(Actor a,long id,long previewId,Filter filter,int page,int size) {
        filter.validate();
        check(!filter.live(),"静态预览不能按获发时间、签收、通知或异常状态筛选");
        Row batch=access.visibleBatch(a,id,false);
        if(previewId<=0||batch.n("previewId")!=previewId)throw stale();
        return overview.page(a,batch,previewId,filter,page,size);
    }
    private List<Row> openIssues(Actor a,long id) {
        var args=new ArrayList<Object>(List.of(a.tenant(),id));
        String sql="""
            SELECT i.id,i.member_id,i.inbox_id,i.delivery_id,i.type FROM issue i
            LEFT JOIN batch_member bm ON bm.tenant_id=i.tenant_id AND bm.batch_id=i.batch_id AND bm.member_id=i.member_id
            JOIN member u ON u.tenant_id=i.tenant_id AND u.id=i.member_id
            WHERE i.tenant_id=? AND i.batch_id=? AND i.status IN ('OPEN','PROCESSING') AND
            """+BatchAccess.visibleLine(a,args,"bm.department_id","u.department_id");
        return db.all(sql+" ORDER BY i.id",args.toArray());
    }
    @Transactional(readOnly=true)
    public Row progress(Actor a,long id) {
        Row b=access.visibleBatch(a,id,false);
        boolean manage=access.manages(a,b);
        var unresolved=openIssues(a,id);
        return Row.id(id).with("status",b.s("status"),"token",progressToken(a,b,manage,unresolved,db.now()));
    }

    // A refresh hint only. It never confers access or substitutes for the approval snapshot.
    private String progressToken(Actor a,Row b,boolean manage,List<Row> issues,Instant at) {
        var args=new ArrayList<Object>(Arrays.asList(at,at,at.minus(Duration.ofHours(24)),a.tenant(),b.id(),b.get("previewId")));
        String sql="""
            SELECT COUNT(*) entries,HEX(BIT_XOR(UNHEX(SHA2(CAST(JSON_ARRAY(
              e.line_no,u.department_id,u.job_id,u.language,d.id,d.status,d.reason,d.file_id,d.approval_id,d.change_review,
              d.attempts,d.last_attempt_at,d.delivered_at,d.due_at,d.last_reminder,g.status,g.ends_at,g.ended_at,
              i.opened_at,i.downloaded_at,rc.signed_at,n.status,n.read_at,n.sent_at,tr.id,tr.status,tr.version,
              g.ends_at<=?,d.due_at<=?,d.last_reminder<=?
            ) AS CHAR),256)))) evidence
            FROM distribution_batch b
            JOIN preview_entry e ON e.tenant_id=b.tenant_id AND e.preview_id=b.preview_id
            JOIN member u ON u.tenant_id=e.tenant_id AND u.id=e.member_id
            LEFT JOIN delivery d ON d.tenant_id=b.tenant_id AND d.batch_id=b.id AND d.member_id=e.member_id
              AND d.device_id=e.device_id AND d.language=e.language
            LEFT JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
            LEFT JOIN inbox_detail di ON di.tenant_id=d.tenant_id AND di.delivery_id=d.id
            LEFT JOIN inbox_item i ON i.tenant_id=d.tenant_id AND i.id=di.inbox_id
            LEFT JOIN receipt rc ON rc.tenant_id=d.tenant_id AND rc.delivery_id=d.id
            LEFT JOIN notice n ON n.tenant_id=i.tenant_id AND n.id=i.notice_id
            LEFT JOIN translation tr ON tr.tenant_id=d.tenant_id AND tr.revision_id=d.revision_id AND tr.language=d.language
            WHERE b.tenant_id=? AND b.id=? AND b.preview_id=? AND
            """+BatchAccess.visibleLine(a,args,"e.department_id","u.department_id");
        var roles=new TreeMap<String,Set<Long>>();
        a.grants().forEach((key,scope)->roles.put(key,new TreeSet<>(scope)));
        return Db.digest(db.json(List.of(a.tenant(),a.id(),roles,manage,issues,
            b.only("id","previewId","status","updatedAt","version","followup","ownerId","departmentId","approvalId","assetTitle"),
            db.one(sql,args.toArray()))));
    }
    @Transactional(readOnly=true)
    public Row detail(Actor a,long id,Filter filter) {
        filter.validate();
        Row b=access.visibleBatch(a,id);
        long t=a.tenant();
        boolean manage=access.manages(a,b);
        boolean disable=a.id()==b.n("ownerId")&&a.can("author",b.n("departmentId"));
        boolean all=manage||access.all(a,"track",id);
        b.with("canManage",manage,"canDisable",disable,"canRemind",a.has("track"),"scoped",!all||
            !(a.scope("track").contains(0L)||a.scope("distribute").contains(0L)));
        var allowed=reachable(a);
        Row pre=b.get("previewId")==null?null:db.one("SELECT * FROM impact_preview WHERE tenant_id=? AND id=?",t,b.n("previewId"));
        List<Row> preview=pre==null?List.of():db.rows(pre.s("rowsJson"));
        List<String> blockers=pre==null||!manage?List.of():db.strings(pre.s("blockers"));
        Row prior=manage&&pre!=null&&!filter.live()?db.find("""
            SELECT rows_json FROM impact_preview WHERE tenant_id=? AND batch_id=? AND id<? ORDER BY id DESC LIMIT 1
            """,t,id,pre.id()):null;
        List<Row> earlier=prior==null?List.of():db.rows(prior.s("rowsJson")).stream().filter(r->visible(a,r,allowed)).filter(filter::matches).toList();
        Instant at=db.now();
        var visible=merge(a,b,preview,deliveries(a,id,at),allowed,at);
        var unresolved=openIssues(a,id);
        var report=BatchTracking.report(visible,unresolved,filter,at);
        List<Row> rows=report.rows();
        Row metrics=report.metrics();
        Row persons=(Row)metrics.get("personStats");
        Row totals=(Row)metrics.get("obligationStats");
        Row job=manage?PreviewJobs.current(db,b):null;
        Row out=flatten(b,!manage).with("previewJob",job);
        if(manage && pre!=null) {
            if(b.is("status","DRAFT"))out.put("approvers",assignments.reviewers(t,"approve",b.n("departmentId"),preview,Set.of(a.id())));
            else out.put("supplementApprovers",assignments.supplements(a,b.n("departmentId"),rows));
        }
        Row ap=b.get("approvalId")==null?null:db.find(
            "SELECT applicant_id,reviewer_id FROM approval WHERE tenant_id=? AND id=?",t,b.n("approvalId"));
        out.with("canViewApproval",ap!=null && (a.id()==ap.n("applicantId") && manage ||
            a.id()==ap.n("reviewerId") && a.can("approve",b.n("departmentId")) && access.all(a,"approve",id)));
        long recalls=all&&b.get("closedAt")!=null?db.count("""
            SELECT count(DISTINCT r.id) FROM recall r JOIN recall_line l ON l.tenant_id=r.tenant_id AND l.recall_id=r.id
            WHERE r.tenant_id=? AND l.batch_id=? AND r.executed_at>=?
            """,t,id,b.instant("closedAt")):0;
        return out.with("progressToken",progressToken(a,b,manage,unresolved,at),
            "rows",rows,"stats","people".equals(filter.unit)?persons:totals,"personStats",persons,"obligationStats",totals,
            "previousRows",earlier,"canSubmit",manage && b.is("status","DRAFT") && pre!=null&&blockers.isEmpty()
                &&(job==null||job.is("status","READY")),
            "blockers",blockers,"events",all?actions.events(a,"BATCH",id):List.of(),"openIssues",report.openIssues(),"postCloseRecalls",recalls,
            "batchTotals",report.batchTotals(),"filterOptions",report.options(),
            "snapshot",all&&b.get("closedSnapshot")!=null?db.parse(b.s("closedSnapshot"),Row.class):null,
            "impact",manage&&pre!=null&&pre.get("contextJson")!=null?db.parse(pre.s("contextJson"),Row.class):null,
            "previewCreatedAt",pre==null?null:pre.get("createdAt"),"previewVersion",pre==null?null:pre.n("version"),"asOf",at);
    }
}
