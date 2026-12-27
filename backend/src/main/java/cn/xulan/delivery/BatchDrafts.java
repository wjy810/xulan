package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.review.Approvals;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class BatchDrafts {
    public record Submission(long previewId,long reviewerId,boolean confirmGaps,String note) {}
    public record Discard(long version,String reason) {}
    private final Db db;
    private final Actions actions;
    private final BatchAccess batches;
    private final PreviewEngine engine;
    private final Approvals approvals;

    public BatchDrafts(Db db,Actions actions,BatchAccess batches,PreviewEngine engine,Approvals approvals) {
        this.db=db;this.actions=actions;this.batches=batches;this.engine=engine;this.approvals=approvals;
    }
    public Row save(Actor a,Long id,Rules r) {
        return actions.run(a,"batch.save."+id,r,()->{
            long t=a.tenant();
            Row seq=db.one("SELECT next_batch FROM tenant WHERE id=? FOR UPDATE",t);
            engine.validate(a,r,true);
            if(id==null) {
                String code="B-%03d".formatted(seq.n("nextBatch"));
                db.update("UPDATE tenant SET next_batch=next_batch+1 WHERE id=?",t);
                long batch=db.insert("""
                    INSERT INTO distribution_batch(tenant_id,code,title,policy_id,revision_id,rules,creator_id,responsible_id,
                      starts_at,ends_at,related_id,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """,t,code,r.title(),r.policyId(),r.revisionId(),db.json(r),a.id(),r.responsibleId(),r.startsAt(),r.endsAt(),r.relatedId(),db.now(),db.now());
                return actions.record(a,"BATCH",batch,"新建批次",code+" · "+r.title()).with("code",code,"version",1);
            }
            Row b=batches.manage(a,id);
            check(b.is("status","DRAFT","RESCHEDULE"),"仅草稿和待重新排期批次可以修改");
            check(r.relatedId()==null||!r.relatedId().equals(id),"不可关联本批次自身");
            changed(db.update("""
                UPDATE distribution_batch SET title=?,policy_id=?,revision_id=?,rules=?,responsible_id=?,starts_at=?,ends_at=?,
                 related_id=?,status='DRAFT',version=version+1,preview_id=NULL,approval_id=NULL,updated_at=? WHERE tenant_id=? AND id=? AND version=?
                """,r.title(),r.policyId(),r.revisionId(),db.json(r),r.responsibleId(),r.startsAt(),r.endsAt(),r.relatedId(),db.now(),t,id,r.version()));
            db.update("DELETE FROM batch_member WHERE tenant_id=? AND batch_id=?",t,id);
            return actions.record(a,"BATCH",id,"更新批次草稿","旧预览失效，需重新计算").with("version",b.n("version")+1);
        });
    }

    public Row discard(Actor a,long id,Discard input) {
        return actions.run(a,"batch.discard."+id,input,()->{
            Row batch=batches.manage(a,id);
            String reason=required(input.reason(),480,"作废原因");
            check(batch.is("status","DRAFT","RESCHEDULE")&&batch.is("followup","OPEN")
                && batch.get("activatedAt")==null,"只能作废尚未批准的草稿或待重新排期批次");
            long t=a.tenant();
            check(db.count("SELECT COUNT(*) FROM delivery WHERE tenant_id=? AND batch_id=?",t,id)==0
                &&db.count("SELECT COUNT(*) FROM approval WHERE tenant_id=? AND type='BATCH' AND target_id=? AND status IN ('PENDING','APPROVED')",t,id)==0,
                "已有待审批单或发放明细，无法作废");
            changed(db.update("""
                UPDATE distribution_batch SET status='DISCARDED',followup='DISCARDED',close_reason=?,closed_at=?,
                  updated_at=?,version=version+1 WHERE tenant_id=? AND id=? AND version=? AND status IN ('DRAFT','RESCHEDULE')
                """,reason,db.now(),db.now(),t,id,input.version()));
            actions.log(a,"BATCH",id,"作废批次草稿",batch.s("code")+" · 未发放，保留历次预览和审批",reason);
            return Row.id(id).with("status","DISCARDED");
        });
    }

    public Row preview(Actor a,long id) {
        return actions.run(a,"batch.preview."+id,id,()->{
            Row b=batches.manage(a,id);
            if(PreviewJobs.busy(PreviewJobs.current(db,b)))throw conflict("PREVIEW_RUNNING","已有预览正在计算，请稍后查看结果");
            return calculate(a,b);
        });
    }
    // Called only after locking and reauthorizing the exact batch in the owner's transaction.
    Row calculate(Actor a,Row b) {
        long t=a.tenant(),id=b.id();
        check(b.is("status","DRAFT"),"只有草稿可重新预览");
        PreviewEngine.Result result=engine.calculate(a,batches.rules(b),true);
        var counts=BatchStats.measure(result.rows(),true,db.now());
        var staticStats=Row.of("people",counts,"obligations",BatchStats.measure(result.rows(),false,db.now()));
        long preview=db.insert("""
            INSERT INTO impact_preview(tenant_id,batch_id,version,rows_json,blockers,fingerprint,created_at,context_json,static_stats)
            VALUES(?,?,?,?,?,?,?,?,?)
            """,t,id,b.n("version"),db.json(result.rows()),db.json(result.blockers()),result.fingerprint(),db.now(),
            db.json(result.context()),db.json(staticStats));
        BatchOverview.index(db,t,preview,id,result.rows().size());
        db.update("UPDATE distribution_batch SET preview_id=?,updated_at=? WHERE tenant_id=? AND id=?",preview,db.now(),t,id);
        return actions.record(a,"BATCH",id,"生成影响预览","候选 "+counts.n("candidates")+" · 应发 "+counts.n("original")+" · 暂缓 "+counts.n("held"))
            .with("previewId",preview,"stats",counts);
    }
    public Row submit(Actor a,long id,Submission in) {
        return actions.run(a,"batch.submit."+id,in,()->{
            long t=a.tenant();
            Row b=batches.manage(a,id);
            if(b.is("status","REVIEW")&&b.n("previewId")==in.previewId) return Row.id(b.n("approvalId"));
            check(b.is("status","DRAFT"),"当前批次不能送审");
            Row latest=PreviewJobs.current(db,b);
            if(latest!=null&&!latest.is("status","READY"))throw stale();
            if(b.n("previewId")==0||b.n("previewId")!=in.previewId) throw stale();
            Row pre=db.one("SELECT * FROM impact_preview WHERE tenant_id=? AND id=? AND batch_id=?",t,in.previewId,id);
            if(pre.n("version")!=b.n("version"))throw stale();
            Rules r=batches.rules(b);
            var current=engine.calculate(a,r,true);
            if(!current.matches(pre.s("fingerprint"))) throw conflict("STALE_SNAPSHOT","名单、文件或版本已变化，请重新预览并确认差异");
            if(!current.blockers().isEmpty()) throw conflict("PREVIEW_BLOCKED",current.blockers().getFirst());
            Row stats=BatchStats.measure(current.rows(),false,db.now());
            check(stats.n("held")==0||in.confirmGaps,"请确认缺译人数、旧版失效影响和跟进责任人");
            Row snap=current.context().with("rows",current.rows(),"rules",r,"stats",stats,"previewId",in.previewId,"batchCode",b.s("code"),
                "personStats",BatchStats.measure(current.rows(),true,db.now()),
                "fingerprint",current.fingerprint(),"responsible",b.s("responsible"),"operatorId",a.id());
            Actor reviewer=approvals.eligible(a,in.reviewerId,"BATCH",b.n("assetId"));
            approvals.requireScope(reviewer,"approve",snap);
            long approval=approvals.open(a,"BATCH",id,b.n("assetId"),r.revisionId(),in.reviewerId,
                b.s("code")+" · "+r.title(),in.note,snap);
            changed(db.update("UPDATE distribution_batch SET status='REVIEW',approval_id=?,updated_at=?,version=version+1 WHERE tenant_id=? AND id=? AND status='DRAFT'",
                approval,db.now(),t,id));
            actions.log(a,"BATCH",id,"提交批次审批","审批 "+approval+" · 应发 "+stats.n("original")+" · 暂缓 "+stats.n("held"),null);
            return Row.id(approval).with("batchId",id);
        });
    }
}
