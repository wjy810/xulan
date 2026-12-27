package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import java.time.*;
import java.util.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.xulan.core.Failure.*;

/** Durable work is defined by SCHEDULED and RUNNING batches and PENDING lines.
 * A restart replays the same IDs. Every recipient gets an independent short transaction. */
@Service
public class Dispatch {
    private static final Logger LOG=LoggerFactory.getLogger(Dispatch.class);
    private final Db db;
    private final TransactionTemplate tx;
    private final Actions actions;
    private final BatchAccess batches;
    private final Eligibility eligibility;
    private final ReleaseFiles releases;
    private final Access access;
    private final WorkLeases leases;
    public Dispatch(Db db,TransactionTemplate tx,Actions actions,BatchAccess batches,Eligibility eligibility,ReleaseFiles releases,Access access,WorkLeases leases) {
        this.leases=leases;
        this.db=db;this.tx=tx;this.actions=actions;this.batches=batches;this.eligibility=eligibility;this.releases=releases;this.access=access;
    }
    @Async("dispatchExecutor") @TransactionalEventListener
    public void queued(BatchApproval.Execute event){execute(event.tenant(),event.id());}

    public void recover() {
        for(Row b:db.all("""
            SELECT b.id,b.tenant_id FROM distribution_batch b WHERE b.followup='OPEN' AND
              (b.status='RUNNING' OR (b.status='SCHEDULED' AND (b.starts_at IS NULL OR b.starts_at<=?)))
              AND NOT EXISTS(SELECT 1 FROM work_lease l WHERE l.tenant_id=b.tenant_id AND l.task_key='dispatch'
                AND l.object_id=b.id AND l.expires_at>UTC_TIMESTAMP(3))
             ORDER BY b.updated_at,b.id LIMIT 25
            """,db.now()))execute(b.n("tenantId"),b.id());
    }
    private Actor system(Row b) {
        return new Actor(b.n("tenantId"),b.n("creatorId"),"分发任务",0,Set.of(),Map.of(),"dispatch:"+b.id()+":"+UUID.randomUUID(),"");
    }
    public void execute(long tenant,long id) {
        try(var lease=leases.acquire(tenant,"dispatch",id)) {
            if(lease==null)return;
            boolean start=Boolean.TRUE.equals(tx.execute(s->activate(tenant,id)));
            if(!start)return;
            for(Row task:db.all("""
                SELECT DISTINCT member_id FROM delivery WHERE tenant_id=? AND batch_id=? AND status='PENDING'
                  AND (retry_after IS NULL OR retry_after<=?)
                ORDER BY member_id LIMIT 500
                """,tenant,id,db.now())) {
                if(!lease.current())return;
                long member=task.n("memberId");
                try {tx.executeWithoutResult(s->send(tenant,id,member));}
                catch(RuntimeException failure) {
                    LOG.warn("Dispatch {} recipient transaction rolled back ({})",id,failure.getClass().getSimpleName());
                    tx.executeWithoutResult(s->failed(tenant,id,member,transientFailure(failure)));
                }
            }
            if(lease.current())tx.executeWithoutResult(s->finish(tenant,id));
        } catch(RuntimeException failure) {
            LOG.warn("Dispatch {} queued for recovery ({})",id,failure.getClass().getSimpleName());
        }
    }
    private boolean activate(long t,long id) {
        Row b=batches.get(t,id,true);
        if(!b.is("followup","OPEN"))return false;
        if(b.is("status","RUNNING"))return b.get("activatedAt")!=null;
        if(!b.is("status","SCHEDULED") || b.get("startsAt")!=null&&db.now().isBefore(b.instant("startsAt")))return false;
        db.one("SELECT id FROM asset WHERE tenant_id=? AND id=? FOR UPDATE",t,b.n("assetId"));
        var approval=db.one("SELECT status,snapshot,applicant_id FROM approval WHERE tenant_id=? AND id=?",t,b.n("approvalId"));
        if(!approval.is("status","APPROVED"))return false;
        Rules r=batches.rules(b);
        Row rev=releases.revision(t,r.revisionId());
        Row snap=db.parse(approval.s("snapshot"),Row.class);
        List<Row> scopes=db.rows(db.json(snap.get("scopes")));
        List<Row> approved=db.rows(db.json(snap.get("rows")));
        Actor system=system(b);
        try {
            releases.verify(rev,db.now(),r);
            Actor sender=access.actor(t,approval.n("applicantId"),system.request(),"");
            sender.require("distribute",rev.n("departmentId"));
            check(rev.is("level",snap.s("level"))&&rev.n("departmentId")==snap.n("departmentId"),"资料权限已变更");
            if(!sender.scope("distribute").contains(0L))
                for(Row line:approved)sender.require("distribute",line.n("departmentId"));
        } catch(Failure denied) {return pause(b,"发放权限、有效期或资料状态已变化，请重新审批");}
        var lines=db.all("SELECT * FROM delivery WHERE tenant_id=? AND batch_id=? ORDER BY id FOR UPDATE",t,id);
        var invalid=new HashSet<Long>();
        var accepted=new HashSet<Long>();
        var ready=new HashSet<Long>();
        var exits=new HashMap<Long,Set<Long>>();
        var departments=eligibility.scope(t,r);
        var bindings=releases.bindings(t,rev);
        for(Row d:lines) {
            if(d.is("status","CANCELLED"))continue;
            long device=d.n("deviceId");
            // A disabled reading may already be marked FAILED by a recall. Its binding
            // still gates this switch and the recall's original reason must survive.
            Row file=bindings.get(d.s("language"));
            if(!d.is("status","HELD") && (file==null||d.n("fileId")!=file.n("fileId")||!file.is("sha256",d.s("fileHash"))
                    ||file.n("translationNo")!=d.n("translationNo"))) invalid.add(device);
            if(d.is("status","FAILED")) {
                if(!r.partial())invalid.add(device);
                continue;
            }
            Row person=eligibility.person(t,d.n("memberId"));
            String why=Eligibility.reason(person,r,departments,d.n("deviceId"));
            if(!why.isBlank()) {cancel(t,d,why);continue;}
            if(!person.is("language",d.s("language"))||d.yes("changeReview")) {
                markChanged(t,d,"人员资格或工作语言变化，需要重新审批");
                if(!r.partial()) invalid.add(d.n("deviceId"));
                continue;
            }
            if(d.is("status","HELD")&&!r.partial()) invalid.add(d.n("deviceId"));
            if(d.is("status","PENDING"))ready.add(device);
            accepted.add(device);
            // Resolve the exact previously approved deliveries, not just a person appearing
            // somewhere on the candidate list. A later grant requires a fresh decision.
            int pos=Math.toIntExact(d.n("previewLine"))-1;
            if(pos<0||pos>=approved.size()) {invalid.add(device);continue;}
            Row original=approved.get(pos);
            if(original.n("deviceId")!=device||original.n("memberId")!=d.n("memberId")) {
                invalid.add(device);
                continue;
            }
            if(original.get("retiring") instanceof Collection<?> ids)
                for(Object value:ids) exits.computeIfAbsent(device,k->new HashSet<>()).add(((Number)value).longValue());
        }
        var empty=new HashSet<Long>();
        for(Row s:scopes) {
            long dev=s.n("deviceId");
            if(!accepted.contains(dev)) {empty.add(dev);continue;}
            Row current=db.find("SELECT revision_id FROM revision_scope WHERE tenant_id=? AND asset_id=? AND device_id=? FOR UPDATE",
                t,b.n("assetId"),dev);
            long old=current==null?0:current.n("revisionId");
            if(old!=s.n("previousId")&&old!=r.revisionId() || releases.retired(t,r.revisionId(),dev)) invalid.add(dev);
            if(dev!=0 && db.count("SELECT COUNT(*) FROM dictionary WHERE tenant_id=? AND id=? AND kind='devices' AND active=1",t,dev)==0)
                invalid.add(dev);
            var oldGrants=db.all("""
                SELECT d.id FROM delivery d JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
                WHERE d.tenant_id=? AND d.asset_id=? AND d.device_id=? AND d.revision_id<>? AND g.status='ACTIVE'
                  AND (g.ends_at IS NULL OR g.ends_at>?) ORDER BY d.id FOR UPDATE
                """,t,b.n("assetId"),dev,r.revisionId(),db.now());
            Set<Long> allowed=exits.getOrDefault(dev,Set.of());
            if(oldGrants.stream().anyMatch(g->!allowed.contains(g.id())))invalid.add(dev);
        }
        if(!invalid.isEmpty()&&!r.partial())return pause(b,"整批等待，文件或版本冲突，旧入口未切换");
        ready.removeAll(invalid);
        if(scopes.stream().noneMatch(s->ready.contains(s.n("deviceId"))))
            return pause(b,invalid.isEmpty()?"没有仍可发放的对象，旧入口未切换":"文件或适用范围变化，未切换旧入口，请重新审批");
        for(Row s:scopes) {
            long dev=s.n("deviceId");
            if(empty.contains(dev)) {
                actions.log(system,"BATCH",id,"保留原适用版本","设备 "+dev+" · 无有效接收义务，未切换",null);
                continue;
            }
            if(invalid.contains(dev)) {
                db.update("""
                    UPDATE delivery SET status='FAILED',change_review=1,reason='文件或适用范围变化，需重新审批'
                    WHERE tenant_id=? AND batch_id=? AND device_id=? AND status='PENDING'
                    """,t,id,dev);
                actions.log(system,"BATCH",id,"暂停范围","设备 "+dev+" · 旧版保持原状态",null);
                continue;
            }
            switchScope(b,dev);
        }
        changed(db.update("""
            UPDATE distribution_batch SET status='RUNNING',activated_at=?,updated_at=?,version=version+1
            WHERE tenant_id=? AND id=? AND status='SCHEDULED'
            """,db.now(),db.now(),t,id));
        actions.log(system,"BATCH",id,"执行切换","按审批快照切换 · 暂停 "+invalid.size()+" 个范围",null);
        return true;
    }
    private boolean pause(Row b,String message) {
        long t=b.n("tenantId");
        db.update("""
            UPDATE delivery SET status='FAILED',reason=?,change_review=1 WHERE tenant_id=? AND batch_id=? AND status='PENDING'
            """,message,t,b.id());
        db.update("UPDATE distribution_batch SET status='PARTIAL',updated_at=? WHERE tenant_id=? AND id=?",db.now(),t,b.id());
        actions.log(system(b),"BATCH",b.id(),"执行暂停",message,null);
        actions.notify(t,b.n("responsibleId"),"批次执行暂停",message,BatchAccess.path(b.id()),"pause:"+b.id());
        return false;
    }
    private void switchScope(Row b,long device) {
        long t=b.n("tenantId"),asset=b.n("assetId"),rid=b.n("revisionId");
        Row old=db.find("SELECT revision_id FROM revision_scope WHERE tenant_id=? AND asset_id=? AND device_id=? FOR UPDATE",t,asset,device);
        if(old!=null&&old.n("revisionId")==rid)return;
        var people=db.all("""
            SELECT DISTINCT d.member_id FROM delivery d JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
            WHERE d.tenant_id=? AND d.asset_id=? AND d.device_id=? AND d.revision_id<>? AND g.status='ACTIVE'
              AND (g.ends_at IS NULL OR g.ends_at>?)
            """,t,asset,device,rid,db.now());
        db.update("""
            UPDATE access_grant g JOIN delivery d ON d.tenant_id=g.tenant_id AND d.id=g.delivery_id
             SET g.status='REPLACED',g.reason=?,g.ended_at=? WHERE d.tenant_id=? AND d.asset_id=? AND d.device_id=?
             AND d.revision_id<>? AND g.status='ACTIVE' AND (g.ends_at IS NULL OR g.ends_at>?)
            ""","由 "+b.s("code")+" 替换",db.now(),t,asset,device,rid,db.now());
        db.update("""
            INSERT INTO revision_scope(tenant_id,asset_id,device_id,revision_id,batch_id,activated_at) VALUES(?,?,?,?,?,?)
            ON DUPLICATE KEY UPDATE revision_id=?,batch_id=?,activated_at=?
            """,t,asset,device,rid,b.id(),db.now(),rid,b.id(),db.now());
        for(Row m:people)actions.notify(t,m.n("memberId"),"设备资料已换版","原入口已失效，请核对我的资料中的版本与语种","/my/assets","replaced:"+b.id()+":"+device);
    }
    private void cancel(long t,Row d,String why) {
        db.update("UPDATE delivery SET status='CANCELLED',reason=? WHERE tenant_id=? AND id=? AND status IN ('PENDING','HELD','FAILED')",why,t,d.id());
    }
    private void markChanged(long t,Row d,String why) {
        db.update("UPDATE delivery SET status='FAILED',reason=?,change_review=1,last_attempt_at=? WHERE tenant_id=? AND id=? AND status IN ('PENDING','HELD','FAILED')",
            why,db.now(),t,d.id());
    }
    private void send(long t,long id,long member) {
        // HR changes take the member lock first. Never wait for it while holding a batch lock.
        db.one("SELECT id FROM member WHERE tenant_id=? AND id=? FOR UPDATE",t,member);
        Row b=batches.get(t,id,true);
        if(!b.is("status","RUNNING")||!b.is("followup","OPEN")||b.get("activatedAt")==null)return;
        Row locked=db.one("SELECT id,department_id,level,status FROM asset WHERE tenant_id=? AND id=? FOR UPDATE",t,b.n("assetId"));
        var pending=db.all("SELECT * FROM delivery WHERE tenant_id=? AND batch_id=? AND member_id=? AND status='PENDING' ORDER BY id FOR UPDATE",t,id,member);
        if(pending.stream().anyMatch(d->d.instant("retryAfter")!=null&&d.instant("retryAfter").isAfter(db.now())))return;
        if(pending.isEmpty())return;
        Rules r=batches.rules(b);
        Row rev=releases.revision(t,r.revisionId());
        rev.with("departmentId",locked.n("departmentId"),"level",locked.s("level"));
        var approved=eligibility.dispatchCheck(t,id,rev);
        Row person=eligibility.person(t,member);
        var scope=eligibility.scope(t,r);
        Instant now=db.now(),end=ReleaseFiles.end(rev,r);
        record InboxKey(long file,boolean required,boolean download) {}
        Map<InboxKey,Long> shared=new HashMap<>();
        for(Row d:pending) {
            String why=Eligibility.reason(person,r,scope,d.n("deviceId"));
            if(!why.isBlank()){cancel(t,d,why);continue;}
            if(!person.is("language",d.s("language"))||!ReleaseFiles.enough(now,end,r)||!releases.valid(t,d) ||
                db.count("SELECT COUNT(*) FROM revision_scope WHERE tenant_id=? AND asset_id=? AND device_id=? AND revision_id=?",
                    t,b.n("assetId"),d.n("deviceId"),r.revisionId())!=1 ||
                !locked.is("status","ACTIVE")||!approved.test(d.n("approvalId"),person.n("departmentId"))) {
                markChanged(t,d,"文件、人员、范围或剩余时间已改变，需重新审批");continue;
            }
            boolean required=d.yes("required");
            Instant due=required?now.plus(Duration.ofHours(r.hours())):null;
            if(!r.repeat()) {
                var prior=db.all("""
                SELECT old.required,old.allow_download FROM delivery old JOIN access_grant g ON g.tenant_id=old.tenant_id AND g.delivery_id=old.id
                WHERE old.tenant_id=? AND old.member_id=? AND old.asset_id=? AND old.device_id=? AND old.language=?
                 AND old.file_id=? AND old.revision_id=? AND g.status='ACTIVE' AND (g.ends_at IS NULL OR g.ends_at>?)
                """,t,member,d.n("assetId"),d.n("deviceId"),d.s("language"),d.n("fileId"),d.n("revisionId"),now);
                boolean covered=prior.stream().anyMatch(p->p.yes("required"));
                if(r.required()&&!required&&!covered) {
                    markChanged(t,d,"原签收义务已失效，需重新预览并批准");continue;
                }
                if(!prior.isEmpty()&&(!required||covered)&&(!d.yes("allowDownload")||prior.stream().anyMatch(p->p.yes("allowDownload")))) {
                    cancel(t,d,"其他批次已有相同授权，未重复发放");continue;
                }
                if(required&&covered) {
                    markChanged(t,d,"收到新的同文件签收义务，需复核下载权限");continue;
                }
            }
            long inbox=shared.computeIfAbsent(new InboxKey(d.n("fileId"),required,d.yes("allowDownload")),key->{
                long item=db.insert("""
                   INSERT INTO inbox_item(tenant_id,member_id,batch_id,file_id,language,required,delivered_at,due_at)
                   VALUES(?,?,?,?,?,?,?,?)
                   """,t,member,id,key.file(),d.s("language"),required,now,due);
                long notice=actions.notify(t,member,required?"您有一份资料待签收":"收到新资料",
                    b.s("assetTitle")+" · V"+b.n("revisionNo")+" · "+d.s("language"),"/inbox/"+item+"/read","delivery:"+item);
                changed(db.update("UPDATE inbox_item SET notice_id=? WHERE tenant_id=? AND id=?",notice,t,item));
                return item;
            });
            db.update("INSERT INTO inbox_detail(tenant_id,inbox_id,delivery_id) VALUES(?,?,?)",t,inbox,d.id());
            db.update("INSERT INTO access_grant(tenant_id,delivery_id,status,starts_at,ends_at) VALUES(?,?,'ACTIVE',?,?)",t,d.id(),now,end);
            changed(db.update("""
                UPDATE delivery SET status='DELIVERED',delivered_at=?,due_at=?,reason='',attempts=attempts+1,last_attempt_at=?,retry_after=NULL
                 WHERE tenant_id=? AND id=? AND status='PENDING'
                """,now,due,now,t,d.id()));
            actions.log(system(b),"BATCH",id,"发放成功","明细 "+d.id()+" · 收件 "+inbox+" · 审批 "+d.n("approvalId"),null);
        }
    }
    private static boolean transientFailure(RuntimeException failure) {
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()) {
            if(cause instanceof org.springframework.dao.TransientDataAccessException||
                cause instanceof java.sql.SQLTransientException)return true;
            if(cause instanceof java.sql.SQLException sql&&(sql.getErrorCode()==1205||sql.getErrorCode()==1213))return true;
        }
        return false;
    }
    private void failed(long t,long id,long member,boolean transientFault) {
        Row b=batches.get(t,id,true);
        if(!b.is("status","RUNNING")||!b.is("followup","OPEN"))return;
        if(transientFault) {
            long failures=db.count("""
                SELECT COALESCE(MAX(transient_failures),0) FROM delivery
                WHERE tenant_id=? AND batch_id=? AND member_id=? AND status='PENDING'
                """,t,id,member);
            if(failures<3) {
                long delay=2L<<failures;
                if(db.update("""
                    UPDATE delivery SET retry_after=?,transient_failures=transient_failures+1,
                      last_attempt_at=?,attempts=attempts+1,reason='短暂写入冲突，等待自动重试'
                    WHERE tenant_id=? AND batch_id=? AND member_id=? AND status='PENDING'
                    """,db.now().plusSeconds(delay),db.now(),t,id,member)>0)
                    actions.log(system(b),"BATCH",id,"发放延后","成员 "+member+" · "+delay+" 秒后自动复核",null);
                return;
            }
        }
        if(db.update("""
            UPDATE delivery SET status='FAILED',reason='收件写入未完成，请重试发放',attempts=attempts+1,last_attempt_at=?,retry_after=NULL
             WHERE tenant_id=? AND batch_id=? AND member_id=? AND status='PENDING'
            """,db.now(),t,id,member)>0)
            actions.log(system(b),"BATCH",id,"发放回滚","成员 "+member+" 的收件写入失败，未生成可用入口",null);
    }
    public void finish(long t,long id) {
        Row b=batches.get(t,id,true);
        if(!b.is("status","RUNNING","PARTIAL"))return;
        Row stats=db.one("""
            SELECT COUNT(*) total,COALESCE(SUM(status='PENDING'),0) pending,COALESCE(SUM(status='DELIVERED'),0) sent,
             COALESCE(SUM(status='HELD'),0) held,COALESCE(SUM(status='FAILED'),0) failures
             FROM delivery WHERE tenant_id=? AND batch_id=? AND status<>'CANCELLED'
            """,t,id);
        String status=stats.n("pending")>0?"RUNNING":stats.n("sent")>0&&stats.n("sent")==stats.n("total")?"DELIVERED":"PARTIAL";
        db.update("UPDATE distribution_batch SET status=?,updated_at=? WHERE tenant_id=? AND id=?",status,db.now(),t,id);
        if(stats.n("held")+stats.n("failures")>0)actions.notify(t,b.n("responsibleId"),"有分发事项待跟进",
            "暂缓 "+stats.n("held")+" 项，失败 "+stats.n("failures")+" 项",BatchAccess.path(id),"attention:"+id+":"+b.n("version"));
    }
}
