package cn.xulan.delivery;

import cn.xulan.core.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.time.Duration;
import org.springframework.transaction.annotation.Transactional;
import static cn.xulan.core.Csv.line;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class BatchExport {
    public record Selection(BatchQuery.Filter filters,Long previewId,String metric,String keyword) {
        public Selection {
            if(filters==null)filters=BatchQuery.Filter.all();
            metric=limited(metric,40,"统计项");
            keyword=limited(keyword,160,"检索词");
        }
        public boolean includes(Row row) {
            String field="people".equals(filters.unit())?"personMetrics":"obligationMetrics";
            if(!metric.isBlank() && !((Collection<?>)row.get(field)).contains(metric))return false;
            if(keyword.isBlank())return true;
            String hay=String.join(" ",row.s("employeeNo"),row.s("name"),row.s("department"),row.s("job"),
                row.s("device"),row.s("fileName"),row.s("reason"),row.s("source"));
            return hay.toLowerCase(Locale.ROOT).contains(keyword.toLowerCase(Locale.ROOT));
        }
    }
    // Tickets issued before the extra columns were introduced must still hash the original bytes.
    private record Stored(BatchQuery.Filter filters,Long previewId,String metric,String keyword,Integer csvVersion) {
        Stored(Selection in){this(in.filters,in.previewId,in.metric,in.keyword,2);}
        Selection selection(){return new Selection(filters,previewId,metric,keyword);}
    }
    private record Report(Row batch,int count,int people,String content,List<String> fields) {
        String hash() {return Db.digest(content);}
        String scope(){return batch.yes("scoped")?"管辖范围内":"全部可见范围";}
    }
    private static final List<String> LEGACY_FIELDS=List.of("批次号","资产编号","工号","姓名","部门","岗位","设备","版本","语种","预览","发放","当前授权",
        "签收截止 UTC","本人签收 UTC","原因","责任人","原始义务编号","资产标题","阅读件文件名",
        "阅读件 SHA-256","原始审批编号","发放审批编号","回执编号","计划生效 UTC","获发时间 UTC",
        "译本号","通知状态","首次打开 UTC","本地下载 UTC","访问权变动原因");
    private static final List<String> FIELDS=java.util.stream.Stream.concat(LEGACY_FIELDS.stream(),
        java.util.stream.Stream.of("地区","签收状态","通知发送 UTC","通知已读 UTC","异常类型","未结工单数")).toList();
    private final Db db;
    private final BatchAccess access;
    private final Actions actions;
    private final BatchQuery query;
    public BatchExport(Actions actions,BatchQuery query,Db db,BatchAccess access){
        this.actions=actions;this.query=query;this.db=db;this.access=access;
    }
    @SuppressWarnings("unchecked")
    private Report report(Actor a,long id,Selection in,boolean legacy) {
        allow(a.has("track")||a.has("distribute"));
        check(in.metric.isBlank()||BatchStats.knownMetric(in.metric),"请选择有效的统计项");
        Row b=query.detail(a,id,in.filters);
        if(in.previewId!=null && b.n("previewId")!=in.previewId)throw stale();
        List<Row> rows=((List<Row>)b.get("rows")).stream().filter(in::includes).toList();
        var csv=new StringBuilder("\uFEFF");
        var fields=legacy?LEGACY_FIELDS:FIELDS;
        csv.append(line(fields.toArray()));
        for(Row r:rows) {
            var cells=new ArrayList<>(Arrays.asList(b.s("code"),b.s("assetCode"),r.s("employeeNo"),r.s("name"),r.s("department"),r.s("job"),
                r.s("device"),r.s("target"),r.s("language"),r.s("result"),r.s("delivery"),r.s("access"),r.get("dueAt"),r.get("signedAt"),
                r.s("reason"),b.s("responsible"),r.id()>0?r.id():null,b.s("assetTitle"),r.s("fileName"),r.s("sha256"),
                r.get("originalApprovalId"),r.get("deliveryApprovalId"),r.get("receiptId"),b.get("startsAt"),r.get("deliveredAt"),
                r.n("translationNo")>0?r.n("translationNo"):null,r.s("notice"),r.get("openedAt"),r.get("downloadedAt"),r.s("accessReason")));
            if(!legacy)Collections.addAll(cells,r.s("region"),r.s("receipt"),r.get("sentAt"),r.get("readAt"),
                String.join("、",(Collection<String>)r.get("exceptions")),r.n("openIssues"));
            csv.append(line(cells.toArray()));
        }
        int people=(int)rows.stream().map(r->r.n("memberId")).distinct().count();
        return new Report(b,rows.size(),people,csv.toString(),fields);
    }
    public Row prepare(Actor a,long id,Selection in){
        return actions.run(a,"batch.export."+id,in,()->{
            check(in.previewId!=null&&in.previewId>0,"请先生成有效的名单预览");
            Report report=report(a,id,in,false);
            check(report.count>0,"当前筛选范围没有可导出的记录");
            var now=db.now();
            long ticket=db.insert("""
                INSERT INTO batch_export(tenant_id,actor_id,batch_id,selection_json,content_hash,row_count,created_at,expires_at)
                VALUES(?,?,?,?,?,?,?,?)
                """,a.tenant(),a.id(),id,db.json(new Stored(in)),report.hash(),report.count,now,now.plus(Duration.ofMinutes(15)));
            actions.log(a,"BATCH",id,"生成核对清单","导出 #"+ticket+" · "+report.scope()+" · "+report.count+" 条明细",null);
            // Command history may be replayed. The count and fields require a fresh authorized read.
            return Row.id(ticket);
        });
    }
    public List<Row> recent(Actor a,long batch) {
        allow(a.has("track")||a.has("distribute"));
        access.visibleBatch(a,batch);
        return db.all("""
            SELECT id,created_at,expires_at FROM batch_export
            WHERE tenant_id=? AND actor_id=? AND batch_id=? AND expires_at>? ORDER BY id DESC LIMIT 5
            """,a.tenant(),a.id(),batch,db.now());
    }
    private Row ticket(Actor a,long id) {
        return db.one("SELECT * FROM batch_export WHERE tenant_id=? AND actor_id=? AND id=?",a.tenant(),a.id(),id);
    }
    private Report recheck(Actor a,Row ticket,Stored in) {
        if(!db.now().isBefore(ticket.instant("expiresAt")))
            throw new Failure(410,"EXPORT_EXPIRED","领取时间已过，请重新生成核对清单");
        var report=report(a,ticket.n("batchId"),in.selection(),in.csvVersion==null);
        if(report.count!=ticket.n("rowCount")||!ticket.is("contentHash",report.hash()))
            throw conflict("STALE_SNAPSHOT","权限范围或清单内容已变化，请刷新报表后重新生成");
        return report;
    }
    @Transactional(readOnly=true)
    public Row describe(Actor a,long id) {
        var t=ticket(a,id);
        var in=db.parse(t.s("selectionJson"),Stored.class);
        var report=recheck(a,t,in);
        return t.only("id","batchId","createdAt","expiresAt").with("rowCount",report.count,"people",report.people,
            "fields",report.fields,"selection",in.selection(),"code",report.batch.s("code"),"scope",report.scope(),
            "filterOptions",report.batch.get("filterOptions"));
    }
    @Transactional
    public ResponseEntity<byte[]> download(Actor a,long id){
        var t=ticket(a,id);
        var report=recheck(a,t,db.parse(t.s("selectionJson"),Stored.class));
        return response(a,report,"领取核对清单","导出 #"+id+" · ");
    }
    @Transactional
    public ResponseEntity<byte[]> csv(Actor a,long id,BatchQuery.Filter filter) {
        return response(a,report(a,id,new Selection(filter,null,"",""),false),"导出核对清单","");
    }
    private ResponseEntity<byte[]> response(Actor a,Report report,String action,String prefix) {
        actions.log(a,"BATCH",report.batch.id(),action,prefix+report.count+" 条明细 · "+report.scope(),null);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(report.batch.s("code")+"-report.csv").build().toString())
            .body(report.content.getBytes(StandardCharsets.UTF_8));
    }
}
