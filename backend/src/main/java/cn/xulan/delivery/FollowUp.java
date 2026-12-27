package cn.xulan.delivery;

import cn.xulan.core.*;
import java.time.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class FollowUp {
    public record Selection(List<Long> rowIds,String type) {
        public Selection {
            check(rowIds!=null&&!rowIds.isEmpty()&&rowIds.size()<=10000&&rowIds.stream().allMatch(Objects::nonNull),"请选择有效明细");
            rowIds=rowIds.stream().distinct().sorted().toList();
        }
    }
    public record Close(boolean exception,String reason) {}
    private final Db db;
    private final Actions actions;
    private final BatchAccess batches;
    private final BatchQuery query;
    private final ApplicationEventPublisher events;
    private final Eligibility eligibility;
    private final ReleaseFiles files;
    public FollowUp(Db db,Actions actions,BatchAccess batches,BatchQuery query,ApplicationEventPublisher events,Eligibility eligibility,ReleaseFiles files) {
        this.db=db;this.actions=actions;this.batches=batches;this.query=query;this.events=events;this.eligibility=eligibility;this.files=files;
    }
    private List<Row> selected(Actor a,long id,Selection in) {
        var args=new ArrayList<Object>(List.of(a.tenant(),id));args.addAll(in.rowIds);
        return db.all("""
            SELECT d.*,g.status access,g.ends_at,i.id inbox_id,i.notice_id,n.status notice,r.signed_at,
              m.department_id,bm.department_id approved_department
            FROM delivery d JOIN member m ON m.tenant_id=d.tenant_id AND m.id=d.member_id
            JOIN batch_member bm ON bm.tenant_id=d.tenant_id AND bm.batch_id=d.batch_id AND bm.member_id=d.member_id
            LEFT JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
            LEFT JOIN inbox_detail di ON di.tenant_id=d.tenant_id AND di.delivery_id=d.id
            LEFT JOIN inbox_item i ON i.tenant_id=d.tenant_id AND i.id=di.inbox_id
            LEFT JOIN notice n ON n.tenant_id=d.tenant_id AND n.id=i.notice_id
            LEFT JOIN receipt r ON r.tenant_id=d.tenant_id AND r.delivery_id=d.id
            WHERE d.tenant_id=? AND d.batch_id=? AND d.id IN
            """+Db.marks(in.rowIds)+" ORDER BY d.id FOR UPDATE",args.toArray());
    }
    private boolean active(Row d) {
        return d.is("access","ACTIVE")&&(d.instant("endsAt")==null||db.now().isBefore(d.instant("endsAt")));
    }
    public Row remind(Actor a,long id,Selection in) {
        return actions.run(a,"batch.remind."+id,in,in.rowIds(),()->{
            a.require("track");
            batches.visibleBatch(a,id);
            Row b=batches.get(a.tenant(),id,true);
            check(BatchAccess.tracking(b),"该批次没有可跟进的已发资料");
            var cutoff=db.now().minus(Duration.ofHours(24));
            var notified=new HashSet<Long>();
            int eligible=0;
            for(Row d:selected(a,id,in)) {
                a.require("track",d.n("departmentId"));a.require("track",d.n("approvedDepartment"));
                if(!d.is("status","DELIVERED")||!d.yes("required")||!active(d)||d.get("signedAt")!=null
                    ||d.get("lastReminder")!=null&&d.instant("lastReminder").isAfter(cutoff))continue;
                long inbox=d.n("inboxId");
                if(notified.add(inbox)) {
                    actions.notify(a.tenant(),d.n("memberId"),"签收提醒","您有一项待签收资料，请查看并确认","/inbox/"+inbox+"/read",
                        "manual:"+inbox+":"+a.request());
                }
                db.update("UPDATE delivery SET last_reminder=? WHERE tenant_id=? AND id=?",db.now(),a.tenant(),d.id());
                eligible++;
            }
            int skipped=in.rowIds.size()-eligible;
            actions.log(a,"BATCH",id,"人工催签","提醒 "+notified.size()+" 个待办 · 跳过 "+skipped+" 项",null);
            return Row.id(id).with("count",notified.size(),"skipped",skipped);
        });
    }
    public Row retry(Actor a,long id,Selection in) {
        return actions.run(a,"batch.retry."+id,in,()->{
            long t=a.tenant();
            Row b=batches.manage(a,id);
            if("NOTICE".equals(in.type))check(BatchAccess.tracking(b),"该批次已结束跟进");
            else BatchAccess.ongoing(b);
            check("DELIVERY".equals(in.type)||"NOTICE".equals(in.type),"请区分发放与通知重试");
            Rules rules=batches.rules(b);
            Row rev=files.revision(t,b.n("revisionId"));
            var approved=eligibility.dispatchCheck(t,id,rev);
            var end=ReleaseFiles.end(rev,rules);
            int count=0;
            var notifications=new HashSet<Long>();
            for(Row d:selected(a,id,in)) {
                if(in.type.equals("NOTICE")) {
                    if(d.is("status","DELIVERED")&&active(d)&&d.is("notice","FAILED")&&notifications.add(d.n("noticeId"))) {
                        actions.retryNotice(t,d.n("noticeId"));count++;
                    }
                } else if(d.is("status","FAILED")&&!d.yes("changeReview")&&b.get("activatedAt")!=null&&
                    approved.test(d.n("approvalId"),d.n("departmentId"))&&
                    ReleaseFiles.enough(db.now(),end,rules)&&files.valid(t,d)&&
                    eligibility.current(t,d,eligibility.person(t,d.n("memberId")),rules)){
                    changed(db.update("""
                        UPDATE delivery SET status='PENDING',reason='',retry_after=NULL,transient_failures=0
                        WHERE tenant_id=? AND id=? AND status='FAILED' AND change_review=0
                        """,t,d.id()));
                    count++;
                }
            }
            if(count>0&&in.type.equals("DELIVERY")) {
                db.update("UPDATE distribution_batch SET status='RUNNING',updated_at=? WHERE tenant_id=? AND id=?",db.now(),t,id);
                events.publishEvent(new BatchApproval.Execute(t,id));
            }
            int skipped=in.rowIds.size()-count;
            actions.log(a,"BATCH",id,in.type.equals("NOTICE")?"重试通知":"重试发放","重试 "+count+" 项 · 跳过 "+skipped,null);
            return Row.id(id).with("count",count,"skipped",skipped);
        });
    }
    private int halt(Actor a,Row b,String why) {
        long id=b.id(),t=a.tenant();
        check(b.is("followup","OPEN") && b.is("status","SCHEDULED","RUNNING","PARTIAL","DELIVERED"),"只能终止跟进中的已批准批次");
        int count=db.update("""
            UPDATE delivery SET status='CANCELLED',reason=? WHERE tenant_id=? AND batch_id=? AND status IN ('PENDING','HELD','FAILED')
            ""","终止 · "+why,t,id);
        db.update("UPDATE distribution_batch SET status='STOPPED',updated_at=?,version=version+1 WHERE tenant_id=? AND id=?",db.now(),t,id);
        db.update("""
            UPDATE approval SET status='STALE',opinion='原批次已终止',decided_at=?
            WHERE tenant_id=? AND target_id=? AND type='SUPPLEMENT' AND status='PENDING'
            """,db.now(),t,id);
        actions.log(a,"BATCH",id,"终止后续工作","停止 "+count+" 项 · 已有授权未撤回",why);
        return count;
    }
    public Row stop(Actor a,long id,String why) {
        return actions.run(a,"batch.stop."+id,why,()->{
            Row b=batches.manage(a,id);
            int count=halt(a,b,required(why,480,"终止原因"));
            return Row.id(id).with("count",count);
        });
    }
    public Row close(Actor a,long id,Close in) {
        return actions.run(a,"batch.close."+id,in,()->{
            Row b=batches.manage(a,id);
            check(b.is("followup","OPEN")&&b.is("status","DELIVERED","PARTIAL","STOPPED","SCHEDULED","RUNNING"),"该批次尚未批准或已结案");
            Row detail=query.detail(a,id,BatchQuery.Filter.all());
            Row stats=(Row)detail.get("stats");
            String reason=in.exception?required(in.reason,480,"未完成原因及后续安排"):limited(in.reason,480,"结案说明");
            if(!in.exception) {
                check(!b.is("status","STOPPED")&&stats.n("current")>0&&stats.n("delivered")==stats.n("current")
                    &&stats.n("signed")==stats.n("requiredCurrent")&&stats.n("recalled")==0&&detail.n("openIssues")==0
                    &&stats.n("noticeFailed")==0,"存在尚未发放、未签收、撤回、通知失败或未结异议，不能正常结案");
            } else if(!b.is("status","STOPPED")) halt(a,b,reason);
            Row snapshot=Row.of("stats",stats,"rows",detail.get("rows"),"openIssues",detail.n("openIssues"),
                "responsibleId",b.n("responsibleId"),"reason",reason,"closedBy",a.id(),"at",db.now());
            changed(db.update("""
                UPDATE distribution_batch SET followup=?,closed_snapshot=?,closed_at=?,close_reason=?,updated_at=?,version=version+1
                WHERE tenant_id=? AND id=? AND followup='OPEN'
                """,in.exception?"EXCEPTION":"CLOSED",db.json(snapshot),db.now(),reason,db.now(),a.tenant(),id));
            actions.log(a,"BATCH",id,in.exception?"终止并记录例外":"正常结案","应发 "+stats.n("current")+" · 已签 "+stats.n("signed")+" · 未结 "+detail.n("openIssues"),reason);
            return Row.id(id);
        });
    }
}
