package cn.xulan.delivery;

import cn.xulan.core.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Read a page of summaries without materializing approval evidence, files or recipient names. */
@Service
public class BatchOverview {
    private final Db db;
    public BatchOverview(Db db){this.db=db;}

    static void index(Db db,long t,long preview,long batch,int size) {
        int inserted=db.update("""
            INSERT INTO preview_entry(tenant_id,preview_id,line_no,member_id,department_id,device_id,language,
                                      decision,requires_sign,has_gap,retiring)
            SELECT p.tenant_id,p.id,j.line_no,j.mid,j.dept,COALESCE(j.device,0),j.lang,j.decision,
                   COALESCE(j.must_sign,0),COALESCE(j.has_gap,0),j.retiring
            FROM impact_preview p JOIN JSON_TABLE(p.rows_json,'$[*]' COLUMNS(
              line_no FOR ORDINALITY, mid BIGINT PATH '$.memberId', dept BIGINT PATH '$.departmentId',
              device BIGINT PATH '$.deviceId', lang VARCHAR(16) PATH '$.language',
              decision VARCHAR(16) PATH '$.result', must_sign TINYINT PATH '$.required',
              has_gap TINYINT PATH '$.gap', retiring TINYINT EXISTS PATH '$.retiring[0]'
            )) j
            WHERE p.tenant_id=? AND p.id=? AND p.batch_id=?
            """,t,preview,batch);
        if(inserted!=size)throw new IllegalStateException("Incomplete preview index");
        db.update("DELETE FROM batch_member WHERE tenant_id=? AND batch_id=?",t,batch);
        db.update("""
            INSERT INTO batch_member(tenant_id,batch_id,member_id,department_id)
            SELECT DISTINCT tenant_id,?,member_id,department_id FROM preview_entry
            WHERE tenant_id=? AND preview_id=?
            """,batch,t,preview);
    }

    static boolean global(Actor a){return a.can("track",0)||a.can("distribute",0);}

    void attach(Actor a,List<Row> batches,Instant at) {
        var dynamic=new LinkedHashMap<Long,Row>();
        for(Row b:batches) {
            String saved=b.s("staticStats");
            boolean issued=b.yes("hasDeliveries");
            b.without("staticStats","hasDeliveries");
            if(b.get("previewId")==null)b.put("stats",BatchStats.grouped(List.of(),0,at));
            else if(global(a)&&!saved.isBlank()&&!issued)
                b.put("stats",db.parse(saved,Row.class).get("obligations"));
            else dynamic.put(b.id(),b);
        }
        if(dynamic.isEmpty())return;
        var ids=dynamic.keySet();
        var counts=new ArrayList<Object>(List.of(a.tenant()));
        counts.addAll(ids);
        String recipients="""
            SELECT bm.batch_id,COUNT(*) candidates FROM batch_member bm
            JOIN member u ON u.tenant_id=bm.tenant_id AND u.id=bm.member_id
            WHERE bm.tenant_id=? AND bm.batch_id IN
            """+Db.marks(ids)+" AND "+BatchAccess.visibleLine(a,counts,"bm.department_id","u.department_id")+" GROUP BY bm.batch_id";
        var totals=db.all(recipients,counts.toArray()).stream().collect(Collectors.toMap(r->r.n("batchId"),r->r.n("candidates")));
        var args=new ArrayList<Object>(List.of(at,at,at.minus(Duration.ofHours(24))));
        String track=BatchAccess.trackLine(a,args,"e.department_id","u.department_id");
        args.add(a.tenant());args.addAll(ids);
        String visible=BatchAccess.visibleLine(a,args,"e.department_id","u.department_id");
        // Only the time boundary predicates are projected here. Both views count states via BatchStats.
        String sql="""
            SELECT b.id batch_id,e.decision result,e.has_gap gap,e.retiring has_retiring,
              COALESCE(d.status,'NONE') delivery,COALESCE(d.required,e.requires_sign) must_sign,
              CASE WHEN g.status='ACTIVE' AND g.ends_at<=? THEN 'EXPIRED' ELSE COALESCE(g.status,'NONE') END grant_state,
              IF(n.status='FAILED','FAILED','') notice_state,
              IF(i.opened_at IS NULL,NULL,1) was_opened,IF(i.downloaded_at IS NULL,NULL,1) was_downloaded,
              IF(rc.signed_at IS NULL,NULL,1) was_signed,IF(rc.signed_at>=d.due_at,1,0) signed_late,
              IF(d.due_at<=? AND (g.ended_at IS NULL OR g.ended_at>=d.due_at)
                AND (g.ends_at IS NULL OR g.ends_at>=d.due_at),1,0) due_while_valid,
              ((d.last_reminder IS NULL OR d.last_reminder<=?) AND %s) may_remind,COUNT(*) weight
            FROM distribution_batch b
            JOIN revision rev ON rev.tenant_id=b.tenant_id AND rev.id=b.revision_id
            JOIN preview_entry e ON e.tenant_id=b.tenant_id AND e.preview_id=b.preview_id
            JOIN member u ON u.tenant_id=e.tenant_id AND u.id=e.member_id
            LEFT JOIN delivery d ON d.tenant_id=b.tenant_id AND d.batch_id=b.id AND d.member_id=e.member_id
              AND d.asset_id=rev.asset_id
              AND d.device_id=e.device_id AND d.language=e.language
            LEFT JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
            LEFT JOIN inbox_detail di ON di.tenant_id=d.tenant_id AND di.delivery_id=d.id
            LEFT JOIN inbox_item i ON i.tenant_id=d.tenant_id AND i.id=di.inbox_id
            LEFT JOIN receipt rc ON rc.tenant_id=d.tenant_id AND rc.delivery_id=d.id
            LEFT JOIN notice n ON n.tenant_id=i.tenant_id AND n.id=i.notice_id
            WHERE b.tenant_id=? AND b.id IN %s AND %s
            GROUP BY b.id,e.decision,e.has_gap,e.retiring,delivery,must_sign,grant_state,notice_state,
              was_opened,was_downloaded,was_signed,signed_late,due_while_valid,may_remind
            """.formatted(track,Db.marks(ids),visible);
        var buckets=db.all(sql,args.toArray()).stream().collect(Collectors.groupingBy(r->r.n("batchId")));
        dynamic.forEach((id,b)->{
            var groups=buckets.getOrDefault(id,List.of());
            for(Row row:groups) {
                row.with("required",row.yes("mustSign"),"access",row.s("grantState"),"notice",row.s("noticeState"),
                    "openedAt",row.get("wasOpened"),"downloadedAt",row.get("wasDownloaded"),"signedAt",row.get("wasSigned"));
                row.put("canRemind",row.yes("mayRemind")&&BatchAccess.tracking(b)&&BatchStats.remindable(row));
            }
            b.put("stats",BatchStats.grouped(groups,totals.getOrDefault(id,0L),at));
        });
    }

    Row page(Actor a,Row batch,long preview,BatchQuery.Filter filter,int page,int size) {
        long t=a.tenant();
        Row header=db.one("""
            SELECT id,version,created_at,static_stats FROM impact_preview
            WHERE tenant_id=? AND id=? AND batch_id=?
            """,t,preview,batch.id());
        var args=new ArrayList<Object>(List.of(t,preview));
        String from="""
            FROM preview_entry e JOIN member u ON u.tenant_id=e.tenant_id AND u.id=e.member_id
            """;
        // Region and job are frozen in the preview. The member table only determines current visibility.
        if(filter.regionId()!=null||filter.jobId()!=null)from+="""
            JOIN impact_preview p ON p.tenant_id=e.tenant_id AND p.id=e.preview_id
            JOIN JSON_TABLE(p.rows_json,'$[*]' COLUMNS(
                line_no FOR ORDINALITY,region_id BIGINT PATH '$.regionId',job_id BIGINT PATH '$.jobId'
            )) frozen ON frozen.line_no=e.line_no
            """;
        from+=" WHERE e.tenant_id=? AND e.preview_id=? AND "+BatchAccess.visibleLine(a,args,"e.department_id","u.department_id");
        if(filter.departmentId()!=null){from+=" AND e.department_id=?";args.add(filter.departmentId());}
        if(filter.regionId()!=null){from+=" AND COALESCE(frozen.region_id,0)=?";args.add(filter.regionId());}
        if(filter.jobId()!=null){from+=" AND COALESCE(frozen.job_id,0)=?";args.add(filter.jobId());}
        if(filter.deviceId()!=null){from+=" AND e.device_id=?";args.add(filter.deviceId());}
        if(filter.language()!=null&&!filter.language().isBlank()){from+=" AND BINARY e.language=?";args.add(filter.language());}
        boolean people="people".equals(filter.unit());
        Object stats;
        if(global(a)&&!filter.filtered()&&header.get("staticStats")!=null)
            stats=db.parse(header.s("staticStats"),Row.class).get(people?"people":"obligations");
        else {
            var rows=db.all("""
                SELECT e.member_id,e.decision result,e.requires_sign required,e.has_gap gap,e.retiring has_retiring,
                  'NONE' delivery
                """+from,args.toArray());
            stats=BatchStats.measure(rows,people,header.instant("createdAt"));
        }
        var slice=db.page("e.line_no",from,"e.line_no",args,page,size);
        @SuppressWarnings("unchecked")
        var numbers=(List<Row>)slice.get("items");
        var items=new ArrayList<Row>();
        if(!numbers.isEmpty()) {
            var params=new ArrayList<Object>(List.of(t,preview));
            for(var number:numbers)params.add(number.n("lineNo"));
            var cells=db.all("""
                SELECT JSON_EXTRACT(p.rows_json,CONCAT('$[',e.line_no-1,']')) entry_json
                FROM preview_entry e JOIN impact_preview p ON p.tenant_id=e.tenant_id AND p.id=e.preview_id
                WHERE e.tenant_id=? AND e.preview_id=? AND e.line_no IN
                """+Db.marks(numbers)+" ORDER BY e.line_no",params.toArray());
            for(Row cell:cells)items.add(db.parse(cell.s("entryJson"),Row.class));
        }
        return slice.with("items",items,"id",batch.id(),"previewId",preview,"version",header.n("version"),
            "createdAt",header.get("createdAt"),"stats",stats);
    }
}
