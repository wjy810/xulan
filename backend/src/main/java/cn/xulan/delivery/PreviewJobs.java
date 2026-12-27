package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import java.util.*;
import org.slf4j.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.xulan.core.Failure.*;

/** Q10. A compute request is bound to one saved draft and its previous preview.
 * The preview, its index and job completion are committed together. */
@Service
public class PreviewJobs {
    private static final Logger LOG=LoggerFactory.getLogger(PreviewJobs.class);
    public record Request(boolean background,Long version) {}
    public record Queued(long tenant,long id) {}
    private static final String FIELDS="""
        id,batch_id,batch_version,status,preview_id,candidates,created_at,started_at,finished_at,error_code,hint
        """;
    private final Db db;
    private final Actions actions;
    private final BatchAccess batches;
    private final BatchDrafts drafts;
    private final Access people;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final WorkLeases leases;

    public PreviewJobs(Db db,Actions actions,BatchAccess batches,BatchDrafts drafts,Access people,
                       ApplicationEventPublisher events,TransactionTemplate tx,WorkLeases leases) {
        this.db=db;this.actions=actions;this.batches=batches;this.drafts=drafts;this.people=people;
        this.events=events;this.tx=tx;this.leases=leases;
    }
    static boolean busy(Row job){return job!=null&&job.is("status","QUEUED","RUNNING");}
    static Row current(Db db,Row b) {
        if(!b.is("status","DRAFT"))return null;
        return db.find("SELECT "+FIELDS+"""
            FROM preview_job WHERE tenant_id=? AND batch_id=? AND batch_version=?
              AND COALESCE(preview_id,base_preview_id) <=> ? ORDER BY id DESC LIMIT 1
            """,b.n("tenantId"),b.id(),b.n("version"),b.get("previewId"));
    }
    public Row submit(Actor a,long id,Request request) {
        return actions.run(a,"batch.plan."+id,request,()->{
            Row b=batches.manage(a,id);
            if(request.version()==null||request.version()!=b.n("version")||!b.is("status","DRAFT"))throw stale();
            Row earlier=current(db,b);
            if(busy(earlier))return Row.id(id).with("jobId",earlier.id(),"status",earlier.s("status"));
            long job=db.insert("""
                INSERT INTO preview_job(tenant_id,batch_id,batch_version,base_preview_id,actor_id,request_id,created_at)
                VALUES(?,?,?,?,?,?,?)
                """,a.tenant(),id,request.version(),b.get("previewId"),a.id(),a.request(),db.now());
            events.publishEvent(new Queued(a.tenant(),job));
            return Row.id(id).with("jobId",job,"status","QUEUED");
        });
    }
    @Transactional(readOnly=true)
    public Row status(Actor a,long id,long job) {
        Row b=batches.visibleBatch(a,id);
        allow(batches.manages(a,b));
        Row item=current(db,b);
        if(item!=null&&item.id()==job)return item;
        db.one("SELECT id FROM preview_job WHERE tenant_id=? AND batch_id=? AND id=?",a.tenant(),id,job);
        return Row.id(job).with("batchId",id,"status","STALE","hint","草稿已变化，请查看当前方案");
    }
    @Async("previewExecutor") @TransactionalEventListener
    public void queued(Queued task){execute(task.tenant(),task.id());}

    public void recover() {
        for(Row job:db.all("""
            SELECT j.id,j.tenant_id FROM preview_job j WHERE j.status IN ('QUEUED','RUNNING')
              AND (j.retry_after IS NULL OR j.retry_after<=?)
              AND NOT EXISTS(SELECT 1 FROM work_lease l WHERE l.tenant_id=j.tenant_id AND l.task_key='preview'
                AND l.object_id=j.id AND l.expires_at>UTC_TIMESTAMP(3))
            ORDER BY j.id LIMIT 10
            """,db.now()))execute(job.n("tenantId"),job.id());
    }
    private void execute(long t,long id) {
        try(var lease=leases.acquire(t,"preview",id)) {
            if(lease==null)return;
            if(db.update("""
                UPDATE preview_job SET status='RUNNING',attempts=attempts+1,started_at=COALESCE(started_at,?),retry_after=NULL
                WHERE tenant_id=? AND id=? AND status IN ('QUEUED','RUNNING') AND (retry_after IS NULL OR retry_after<=?)
                """,db.now(),t,id,db.now())!=1)return;
            try {
                tx.executeWithoutResult(s->compute(t,id));
            } catch(Failure failure) {
                boolean stale="STALE_SNAPSHOT".equals(failure.code);
                stop(t,id,stale?"STALE":"FAILED",failure.code,failure.getMessage());
            } catch(RuntimeException failure) {
                LOG.warn("Preview {} rolled back ({})",id,failure.getClass().getSimpleName());
                if(db.update("""
                    UPDATE preview_job SET status='QUEUED',retry_after=?
                    WHERE tenant_id=? AND id=? AND status='RUNNING' AND attempts<3
                    """,db.now().plusSeconds(3),t,id)==0)
                    stop(t,id,"FAILED","PREVIEW_FAILED","预览暂时无法完成，请稍后重新计算");
            }
        }
    }
    private void stop(long t,long id,String status,String code,String hint) {
        db.update("""
            UPDATE preview_job SET status=?,error_code=?,hint=?,finished_at=?
            WHERE tenant_id=? AND id=? AND status='RUNNING'
            """,status,code,hint.substring(0,Math.min(220,hint.length())),db.now(),t,id);
    }
    private void compute(long t,long id) {
        Row job=db.one("SELECT * FROM preview_job WHERE tenant_id=? AND id=? FOR UPDATE",t,id);
        if(!job.is("status","RUNNING"))return;
        Row b=batches.get(t,job.n("batchId"),true);
        if(!b.is("status","DRAFT")||b.n("version")!=job.n("batchVersion")||b.n("previewId")!=job.n("basePreviewId"))throw stale();
        Actor actor=people.actor(t,job.n("actorId"),job.s("requestId"),"");
        allow(batches.manages(actor,b));
        Row result=drafts.calculate(actor,b);
        changed(db.update("""
            UPDATE preview_job SET status='READY',preview_id=?,candidates=?,finished_at=?
            WHERE tenant_id=? AND id=? AND status='RUNNING'
            """,result.n("previewId"),((Row)result.get("stats")).n("candidates"),db.now(),t,id));
    }
}
