package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import cn.xulan.review.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class BatchApproval implements ReviewTarget {
    public record Execute(long tenant,long id) {}
    public record Supplement(List<Long> rowIds,long reviewerId,String note) {}
    private final Db db;
    private final Actions actions;
    private final Approvals approvals;
    private final Access access;
    private final BatchAccess batches;
    private final BatchQuery query;
    private final PreviewEngine engine;
    private final ReleaseFiles releases;
    private final Eligibility eligibility;
    private final ApplicationEventPublisher events;
    public BatchApproval(Db db,Actions actions,Approvals approvals,Access access,BatchAccess batches,BatchQuery query,
                         PreviewEngine engine,ReleaseFiles releases,Eligibility eligibility,ApplicationEventPublisher events) {
        this.db=db;this.actions=actions;this.approvals=approvals;this.access=access;this.batches=batches;this.query=query;
        this.engine=engine;this.releases=releases;this.eligibility=eligibility;this.events=events;
    }
    @Override public boolean handles(String type){return type.equals("BATCH")||type.equals("SUPPLEMENT");}
    @Override public String apply(Actor a,Row p,Row snap,String status,boolean confirmed) {
        long t=a.tenant(),id=p.n("targetId");
        Row b=batches.get(t,id,true);
        if(p.is("type","SUPPLEMENT")) {
            if(status.equals("APPROVED")) return approveSupplement(a,p,snap,b);
            actions.log(a,"BATCH",id,"补发申请未通过","原义务保持不变 · "+status,null);
            return status;
        }
        if(!b.is("status","REVIEW") || b.n("approvalId")!=p.id() || b.n("previewId")!=snap.n("previewId")) throw stale();
        if(!status.equals("APPROVED")) return reject(a,b,status,false,"本轮审批已结束，请修改后重新预览");
        Rules rules=batches.rules(b);
        if(rules.startsAt()!=null&&!rules.startsAt().isAfter(db.now()))
            return reject(a,b,"STALE",true,"计划时间已过，请重新排期并送审");
        List<Row> rows=db.rows(db.json(snap.get("rows")));
        check(confirmed||rows.stream().noneMatch(x->x.is("result","HELD")),"请单独确认缺译人员与旧入口失效的影响");
        try {
            Actor sender=access.actor(t,p.n("applicantId"),a.request(),"");
            var current=engine.calculate(sender,rules,false);
            if(!current.matches(snap.s("fingerprint"))||!current.blockers().isEmpty())throw stale();
        } catch(Failure f) {
            return reject(a,b,"STALE",false,"策略、文件、人员或版本已变更，请重新核对并送审");
        }
        for(Row line:rows) {
            if(!line.is("result","READY","HELD")) continue;
            boolean held=line.is("result","HELD");
            db.update("""
                INSERT INTO delivery(tenant_id,batch_id,member_id,asset_id,revision_id,device_id,language,file_id,translation_no,
                  approval_id,status,required,allow_download,reason,created_at,file_hash,preview_line,original_approval_id)
                  VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,t,id,line.n("memberId"),b.n("assetId"),b.n("revisionId"),line.n("deviceId"),line.s("language"),
                held?null:line.n("fileId"),held?0:line.n("translationNo"),p.id(),held?"HELD":"PENDING",
                line.yes("required"),line.yes("allowDownload"),held?line.s("reason"):"",db.now(),held?null:line.s("sha256"),line.n("line"),p.id());
        }
        changed(db.update("UPDATE distribution_batch SET status='SCHEDULED',updated_at=?,version=version+1 WHERE tenant_id=? AND id=? AND status='REVIEW'",
            db.now(),t,id));
        actions.log(a,"BATCH",id,"批准分发","已锁定原始义务 · 审批 "+p.id(),null);
        if(rules.startsAt()==null) events.publishEvent(new Execute(t,id));
        return status;
    }
    private String reject(Actor a,Row b,String status,boolean reschedule,String reason) {
        db.update("UPDATE distribution_batch SET status=?,version=version+1,preview_id=NULL,updated_at=? WHERE tenant_id=? AND id=?",
            reschedule?"RESCHEDULE":"DRAFT",db.now(),a.tenant(),b.id());
        actions.log(a,"BATCH",b.id(),"退回批次",reason,null);
        return status;
    }
    @SuppressWarnings("unchecked")
    public Row supplement(Actor a,long id,Supplement in) {
        return actions.run(a,"batch.supplement."+id,in,()->{
            long t=a.tenant();
            Row b=batches.manage(a,id);
            BatchAccess.ongoing(b);
            check(b.get("activatedAt")!=null,"请先完成原批次切换");
            check(in.rowIds()!=null&&!in.rowIds().isEmpty(),"请选择待补发明细");
            var selection=new HashSet<>(in.rowIds());
            List<Row> lines=new ArrayList<>();
            Row detail=query.detail(a,id,BatchQuery.Filter.all());
            for(Row r:(List<Row>)detail.get("rows")) {
                if(!selection.contains(r.id()))continue;
                if(!r.yes("canSupplement"))throw conflict("TRANSLATION_PENDING","仅可补发原暂缓且译文已批准、时间充足的明细");
                Row proposed=(Row)r.get("proposedFile");
                r.putAll(proposed);
                r.with("result","READY","delivery","PENDING","reason","原暂缓 · 新译文已批准，申请补发");
                lines.add(r);
            }
            check(lines.size()==selection.size(),"仅允许选择原批次内有权查看的暂缓明细");
            Row rev=releases.revision(t,b.n("revisionId"));
            Row snapshot=Row.of("rows",lines,"stats",BatchStats.measure(lines,false,db.now()),"revisionNo",b.n("revisionNo"),
                "departmentId",rev.n("departmentId"),"level",rev.s("level"),
                "personStats",BatchStats.measure(lines,true,db.now()),
                "rules",batches.rules(b),"assetTitle",b.s("assetTitle"),"batchCode",b.s("code"),
                "previewId",b.n("previewId"),"originalApprovalId",b.n("approvalId"));
            Actor reviewer=approvals.eligible(a,in.reviewerId,"SUPPLEMENT",b.n("assetId"));
            approvals.requireScope(reviewer,"approve",snapshot);
            long approval=approvals.open(a,"SUPPLEMENT",id,b.n("assetId"),b.n("revisionId"),in.reviewerId,
                b.s("code")+" · "+b.s("title")+" 补发",in.note,snapshot);
            actions.log(a,"BATCH",id,"申请增量补发",lines.size()+" 项 · 审批 "+approval,null);
            return Row.id(approval).with("count",lines.size());
        });
    }
    private String approveSupplement(Actor a,Row p,Row snap,Row b) {
        long t=a.tenant();
        if(!b.is("followup","OPEN")||!b.is("status","PARTIAL","RUNNING"))return "STALE";
        Rules rules=batches.rules(b);
        Row rev=releases.revision(t,b.n("revisionId"));
        if(!ReleaseFiles.enough(db.now(),ReleaseFiles.end(rev,rules),rules)
            ||snap.get("departmentId")!=null&&(rev.n("departmentId")!=snap.n("departmentId")||!rev.is("level",snap.s("level"))))return "STALE";
        Map<String,Row> files=releases.bindings(t,rev);
        List<Row> lines=db.rows(db.json(snap.get("rows")));
        Actor sender;
        try{sender=access.actor(t,p.n("applicantId"),a.request(),"");}catch(Failure ignored){return "STALE";}
        if(!batches.manages(sender,b))return "STALE";
        for(Row line:lines) {
            Row d=db.one("SELECT * FROM delivery WHERE tenant_id=? AND batch_id=? AND id=? FOR UPDATE",t,b.id(),line.id());
            Row file=files.get(d.s("language"));
            if(!d.is("status","HELD") || file==null||file.n("fileId")!=line.n("fileId")||file.n("translationNo")!=line.n("translationNo")
                || !file.is("sha256",line.s("sha256"))||!eligibility.current(t,d,eligibility.person(t,d.n("memberId")),rules)) return "STALE";
            if(db.count("SELECT count(*) FROM revision_scope WHERE tenant_id=? AND asset_id=? AND device_id=? AND revision_id=?",
                t,d.n("assetId"),d.n("deviceId"),d.n("revisionId"))==0) return "STALE";
        }
        for(Row line:lines) {
            changed(db.update("""
                UPDATE delivery SET status='PENDING',file_id=?,translation_no=?,file_hash=?,approval_id=?,reason=''
                 WHERE tenant_id=? AND batch_id=? AND id=? AND status='HELD'
                """,line.n("fileId"),line.n("translationNo"),line.s("sha256"),p.id(),t,b.id(),line.id()));
        }
        db.update("UPDATE distribution_batch SET status='RUNNING',updated_at=? WHERE tenant_id=? AND id=?",db.now(),t,b.id());
        actions.log(a,"BATCH",b.id(),"批准补发",lines.size()+" 条原暂缓义务 · 审批 "+p.id(),null);
        events.publishEvent(new Execute(t,b.id()));
        return "APPROVED";
    }
}
