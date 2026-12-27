package cn.xulan.delivery;

import cn.xulan.asset.AssetAccess;
import cn.xulan.core.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class RecallService {
    public record Request(List<Long> rowIds,String type,Long previewId,String reason) {}
    public record Retirement(List<Long> deviceIds,Long previewId,String reason) {}
    public record FileRequest(long revisionId,String language,Long previewId,String reason) {}
    private record Boundary(Long batch,long asset,String type,List<Long> selection,List<Row> bindings) {}
    private record Impact(List<Row> targets,Row stats,String fingerprint) {}
    private final Db db;
    private final Actions actions;
    private final BatchAccess batches;
    private final AssetAccess assets;
    public RecallService(Db db,Actions actions,BatchAccess batches,AssetAccess assets) {
        this.db=db;this.actions=actions;this.batches=batches;this.assets=assets;
    }
    private static String binding(Row d){return d.n("revisionId")+"|"+d.s("language")+"|"+d.n("fileId");}
    private static Row file(Row d){return d.only("revisionId","language","fileId","fileName","revisionNo");}

    public Row batch(Actor a,long id,Request in,boolean execute) {
        return actions.run(a,"batch.recall."+execute+"."+id,in,()->{
            long t=a.tenant();
            check("WRONG_TARGET".equals(in.type)||"BAD_FILE".equals(in.type),"请选择错误类型");
            check(in.rowIds!=null&&!in.rowIds.isEmpty()&&in.rowIds.stream().allMatch(n->n!=null&&n>0),"请选择需撤回的明细");
            Row b=batches.get(t,id,execute);
            Row x=assets.get(a,b.n("assetId"),execute);
            boolean global="BAD_FILE".equals(in.type);
            if(global)assets.requireOwner(a,x);else allow(batches.manages(a,b));
            List<Long> ids=in.rowIds.stream().distinct().sorted().toList();
            var args=new ArrayList<Object>(List.of(t,id));args.addAll(ids);
            List<Row> selected=db.all("""
                SELECT d.id,d.revision_id,d.language,d.file_id,u.name file_name,r.number revision_no
                FROM delivery d JOIN revision r ON r.tenant_id=d.tenant_id AND r.id=d.revision_id
                LEFT JOIN upload u ON u.tenant_id=d.tenant_id AND u.id=d.file_id
                WHERE d.tenant_id=? AND d.batch_id=? AND d.id IN
                """+Db.marks(ids)+" ORDER BY d.id"+(execute?" FOR UPDATE OF d":""),args.toArray());
            if(selected.size()!=ids.size())throw stale();
            if(global)check(selected.stream().allMatch(row->row.n("fileId")!=0),"缺译明细尚无阅读件，请仅选择已确定文件的行");
            List<Row> bindings=selected.stream().filter(r->r.n("fileId")!=0).map(RecallService::file).distinct().toList();
            Boundary scope=new Boundary(id,x.id(),in.type,ids,bindings);
            return process(a,scope,in.previewId,in.reason,execute);
        });
    }
    public Row asset(Actor a,long id,long fileId,FileRequest in,boolean execute) {
        return actions.run(a,"file.disable."+execute+"."+id+"."+fileId,in,()->{
            long t=a.tenant();
            assets.requireOwner(a,assets.get(a,id,execute));
            Row rev=assets.revision(t,in.revisionId,execute);
            check(rev.n("assetId")==id&&rev.is("status","APPROVED"),"请确认当前业务文件对应的资产和源稿");
            String lang=required(in.language,16,"语种");
            boolean source=rev.is("language",lang)&&rev.n("readingId")==fileId;
            check(source||db.count("""
                SELECT COUNT(*) FROM translation WHERE tenant_id=? AND revision_id=? AND reading_id=? AND language=? AND status='APPROVED'
                """,t,rev.id(),fileId,lang)==1,"所选文件与该版本、语种不匹配");
            Row file=db.one("SELECT id file_id,name file_name FROM upload WHERE tenant_id=? AND id=?",t,fileId)
                .with("revisionId",rev.id(),"language",lang,"revisionNo",rev.n("number"));
            return process(a,new Boundary(null,id,"BAD_FILE",List.of(),List.of(file)),in.previewId,in.reason,execute);
        });
    }
    public Row retire(Actor a,long revision,Retirement in,boolean execute) {
        return actions.run(a,"revision.retire."+execute+"."+revision,in,()->{
            long t=a.tenant();
            Row ref=assets.revision(t,revision,false);
            Row asset=assets.get(a,ref.n("assetId"),execute);
            assets.requireOwner(a,asset);
            AssetAccess.editable(asset);
            Row rev=assets.revision(t,revision,execute);
            check(rev.is("status","APPROVED"),"仅已审修订可以退役");
            check(in.deviceIds!=null&&!in.deviceIds.isEmpty()&&in.deviceIds.stream().allMatch(id->id!=null&&id>=0),
                "请选择当前生效的机型范围");
            var selection=in.deviceIds.stream().distinct().sorted().toList();
            var devices=db.all("""
                SELECT s.revision_id,s.device_id,s.batch_id,s.activated_at,COALESCE(d.name,'通用资料') device
                FROM revision_scope s LEFT JOIN dictionary d ON d.tenant_id=s.tenant_id AND d.id=s.device_id
                WHERE s.tenant_id=? AND s.asset_id=? AND s.revision_id=? ORDER BY s.device_id
                """+(execute?" FOR UPDATE OF s":""),t,asset.id(),revision);
            if(!devices.stream().map(d->d.n("deviceId")).toList().containsAll(selection))throw stale();
            devices.forEach(d->d.with("retire",selection.contains(d.n("deviceId"))));
            Row result=process(a,new Boundary(null,asset.id(),"RETIRE",selection,devices),in.previewId,in.reason,execute);
            if(execute) {
                for(long device:selection) {
                    changed(db.update("""
                        DELETE FROM revision_scope WHERE tenant_id=? AND asset_id=? AND revision_id=? AND device_id=?
                        """,t,asset.id(),revision,device));
                    db.update("""
                        INSERT INTO retired_scope(tenant_id,revision_id,device_id,recall_id,retired_at) VALUES(?,?,?,?,?)
                        """,t,revision,device,result.id(),db.now());
                }
                db.update("UPDATE asset SET updated_at=?,version=version+1 WHERE tenant_id=? AND id=?",db.now(),t,asset.id());
            }
            return result;
        });
    }
    private Row process(Actor a,Boundary scope,Long previewId,String reason,boolean execute) {
        long t=a.tenant();
        for(Row file:scope.bindings) if(scope.type.equals("BAD_FILE")&&
            assets.disabled(t,file.n("revisionId"),file.s("language"),file.n("fileId")))throw conflict("FILE_UNAVAILABLE","该阅读件已停用");
        boolean retiring=scope.type.equals("RETIRE");
        Impact impact=impact(t,scope,execute);
        if(!execute) {
            check(scope.batch==null||!impact.targets.isEmpty(),"没有可撤回的有效授权或未发明细");
            long preview=db.insert("""
                INSERT INTO recall(tenant_id,batch_id,actor_id,type,targets,fingerprint,created_at,asset_id,bindings)
                VALUES(?,?,?,?,?,?,?,?,?)
                """,t,scope.batch,a.id(),scope.type,db.json(impact.targets.stream().map(Row::id).toList()),
                impact.fingerprint,db.now(),scope.asset,db.json(scope.bindings));
            return impact.stats.with("id",preview);
        }
        String why=required(reason,460,retiring?"退役原因":"撤回原因");
        check(previewId!=null,"请先预览影响范围");
        Row prior=db.one("SELECT * FROM recall WHERE tenant_id=? AND actor_id=? AND id=? FOR UPDATE",t,a.id(),previewId);
        if(prior.get("executedAt")!=null||!prior.is("fingerprint",impact.fingerprint))throw stale();
        boolean global=scope.type.equals("BAD_FILE");
        if(global) for(Row file:scope.bindings) {
            db.update("""
                INSERT INTO disabled_file(tenant_id,revision_id,language,file_id,reason,disabled_at) VALUES(?,?,?,?,?,?)
                """,t,file.n("revisionId"),file.s("language"),file.n("fileId"),why,db.now());
            db.update("""
                UPDATE translation SET status='DISABLED' WHERE tenant_id=? AND revision_id=? AND language=? AND reading_id=?
                """,t,file.n("revisionId"),file.s("language"),file.n("fileId"));
        }
        var byBatch=new HashMap<Long,Integer>();
        var disposal=new HashSet<Long>();
        var correction=new HashSet<Long>();
        for(Row d:impact.targets) {
            long bid=d.n("batchId"),member=d.n("memberId");
            String message=global?"资料内容有误，已停用阅读件":retiring?"适用机型的旧修订已退役":"本批次资料已撤回";
            Long notice=null;
            if(d.is("status","DELIVERED")) {
                // Keep the original end time and reason when a historical source is investigated.
                if(d.is("access","ACTIVE")) changed(db.update("""
                    UPDATE access_grant SET status='REVOKED',reason=?,ended_at=? WHERE tenant_id=? AND delivery_id=? AND status='ACTIVE'
                    """,why,db.now(),t,d.id()));
                if(d.is("access","ACTIVE")||d.get("downloadedAt")!=null||d.get("openedAt")!=null)
                    notice=actions.notify(t,member,message,d.get("downloadedAt")!=null?"请停止使用已下载的副本，并联系主管核实处置。":"请在我的资料中核对当前可用内容。",
                        "/my/assets","recall:"+previewId+":"+d.n("inboxId"));
            } else {
                changed(db.update("""
                    UPDATE delivery SET status=?,change_review=?,reason=? WHERE tenant_id=? AND id=? AND status IN ('PENDING','FAILED','HELD')
                    """,global?"FAILED":"CANCELLED",global,why,t,d.id()));
            }
            db.update("""
                INSERT INTO recall_line(tenant_id,recall_id,delivery_id,batch_id,prior_status,downloaded,notice_id) VALUES(?,?,?,?,?,?,?)
                """,t,previewId,d.id(),bid,d.s("status"),d.get("downloadedAt")!=null,notice);
            if(d.get("downloadedAt")!=null&&disposal.add(d.n("inboxId"))) {
                ticket(t,previewId,d,"COPY","核实已下载副本处置","请核对通知送达情况，确认副本停用并记录说明。"+why);
            }
            if(global&&correction.add(bid))ticket(t,previewId,d,"CORRECTION","阅读件纠错","阅读件已停用，请跟进重新审校和分发。"+why);
            byBatch.merge(bid,1,Integer::sum);
        }
        for(var update:byBatch.entrySet()) {
            long bid=update.getKey();
            db.update("UPDATE distribution_batch SET updated_at=? WHERE tenant_id=? AND id=?",db.now(),t,bid);
            long contact=db.count("SELECT responsible_id FROM distribution_batch WHERE tenant_id=? AND id=?",t,bid);
            actions.notify(t,contact,"撤回处置","请核查 "+update.getValue()+" 条相关明细及副本处置",BatchAccess.path(bid),"recall-contact:"+previewId+":"+bid);
            actions.log(a,"BATCH",bid,global?"停用错误阅读件":retiring?"修订退役":"撤回误发来源","撤回 "+previewId+" · 影响 "+update.getValue()+" 项",why);
        }
        changed(db.update("UPDATE recall SET executed_at=?,reason=? WHERE tenant_id=? AND id=? AND executed_at IS NULL",db.now(),why,t,previewId));
        String label=retiring?"修订 "+scope.bindings.getFirst().n("revisionId")+" · 退役 "+impact.stats.get("devices"):"撤回 "+previewId;
        actions.log(a,"ASSET",scope.asset,global?"停用业务阅读件":retiring?"按机型退役修订":"批次定向撤回",
            label+" · 影响 "+impact.targets.size()+" 条",why);
        return impact.stats.with("id",previewId,"copied",disposal.size());
    }
    private void ticket(long t,long recall,Row row,String type,String title,String detail) {
        db.update("""
            INSERT INTO issue(tenant_id,batch_id,member_id,inbox_id,type,title,detail,created_at,recall_id,delivery_id)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,t,row.n("batchId"),row.n("memberId"),row.get("inboxId"),type,title+" · "+row.s("batchCode")+" "+row.s("language"),
            detail,db.now(),recall,row.id());
    }
    private Impact impact(long t,Boundary scope,boolean execute) {
        boolean global=scope.type.equals("BAD_FILE");
        boolean retiring=scope.type.equals("RETIRE");
        Set<String> files=scope.bindings.stream().map(RecallService::binding).collect(Collectors.toSet());
        var now=db.now();
        var params=new ArrayList<Object>(List.of(now,t,scope.asset));
        String eligible;
        if(global) {
            // Use the exact business binding, never the underlying deduplicated blob.
            var tuples=new StringJoiner(",");
            for(Row file:scope.bindings) {
                tuples.add("(?,?,?)");
                params.add(file.n("revisionId"));params.add(file.s("language"));params.add(file.n("fileId"));
            }
            eligible="d.status IN ('DELIVERED','PENDING','HELD','FAILED') AND (d.revision_id,d.language,d.file_id) IN ("+tuples+")";
        } else {
            eligible="((g.status='ACTIVE' AND (g.ends_at IS NULL OR g.ends_at>?)) OR d.status IN ('PENDING','HELD','FAILED'))";
            params.add(now);
        }
        var all=db.all("""
            SELECT d.id,d.member_id,d.batch_id,b.code batch_code,d.device_id,d.revision_id,d.language,d.file_id,d.status,d.required,
              CASE WHEN g.status='ACTIVE' AND g.ends_at<=? THEN 'EXPIRED' ELSE g.status END access,
              i.id inbox_id,i.opened_at,i.downloaded_at,r.signed_at
            FROM delivery d JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id
            LEFT JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
            LEFT JOIN inbox_detail di ON di.tenant_id=d.tenant_id AND di.delivery_id=d.id
            LEFT JOIN inbox_item i ON i.tenant_id=d.tenant_id AND i.id=di.inbox_id
            LEFT JOIN receipt r ON r.tenant_id=d.tenant_id AND r.delivery_id=d.id
            WHERE d.tenant_id=? AND d.asset_id=? AND
            """+eligible+" ORDER BY d.id"+(execute?" FOR UPDATE OF d,g,i":""),params.toArray());
        Set<Long> selected=new HashSet<>(scope.selection);
        var targets=all.stream().filter(row->retiring?row.n("revisionId")==scope.bindings.getFirst().n("revisionId")
            && selected.contains(row.n("deviceId")):global?files.contains(binding(row)):selected.contains(row.id())).toList();
        if(!retiring&&!global&&targets.size()!=selected.size())throw stale();
        var targetIds=targets.stream().map(Row::id).collect(Collectors.toSet());
        var retained=all.stream().filter(g->g.is("access","ACTIVE")&&!targetIds.contains(g.id()))
            .map(g->g.n("memberId")+"|"+binding(g)).collect(Collectors.toSet());
        long elsewhere=targets.stream().filter(g->retained.contains(g.n("memberId")+"|"+binding(g))).count();
        Row stats=Row.of("count",targets.size(),"pending",targets.stream().filter(g->!g.is("status","DELIVERED")).count(),
            "active",targets.stream().filter(d->d.is("access","ACTIVE")).count(),
            "historical",targets.stream().filter(d->d.is("status","DELIVERED")&&!d.is("access","ACTIVE")).count(),
            "opened",targets.stream().filter(g->g.get("openedAt")!=null).count(),
            "downloaded",targets.stream().filter(d->d.get("downloadedAt")!=null).map(d->d.n("inboxId")).distinct().count(),
            "signed",targets.stream().filter(g->g.get("signedAt")!=null).count(),"retained",elsewhere,
            "files",scope.bindings.stream().map(x->x.s("fileName")+" · V"+x.n("revisionNo")+" · "+x.s("language")).toList(),
            "batches",targets.stream().map(x->x.s("batchCode")).distinct().toList());
        if(retiring) {
            stats.without("files").with(
                "devices",scope.bindings.stream().filter(d->d.yes("retire")).map(d->d.s("device")).toList(),
                "remaining",scope.bindings.stream().filter(d->!d.yes("retire")).map(d->d.s("device")).toList(),
                "active",targets.stream().filter(d->d.is("access","ACTIVE")).count(),
                "unsigned",targets.stream().filter(d->d.is("access","ACTIVE")&&d.yes("required")&&d.get("signedAt")==null).count(),
                "held",targets.stream().filter(d->d.is("status","HELD")).count(),
                "downloaded",targets.stream().filter(d->d.get("downloadedAt")!=null).map(d->d.n("inboxId")).distinct().count());
        }
        return new Impact(targets,stats,Db.digest(db.json(List.of(scope,targets,stats))));
    }
}
