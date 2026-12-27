package cn.xulan.review;

import cn.xulan.asset.*;
import cn.xulan.core.*;
import cn.xulan.identity.Access;
import cn.xulan.storage.Vault;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class Manuscripts implements ReviewTarget {
    public record Submit(long reviewerId,String note) {}
    public record Assign(String language,long translatorId,long proofreaderId,Instant dueAt,String note,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long referenceTaskId,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long referenceNumber) {}
    public record TranslationInput(long fileId,String note,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long version) {}
    public record Reassign(long version,long translatorId,long proofreaderId,Instant dueAt,String reason) {}
    private final Db db;
    private final Access access;
    private final AssetAccess assets;
    private final AssetQuery query;
    private final Actions actions;
    private final Approvals approvals;
    private final Vault vault;

    public Manuscripts(Db db,Access access,AssetAccess assets,AssetQuery query,Actions actions,Approvals approvals,Vault vault) {
        this.db=db;this.access=access;this.assets=assets;this.query=query;this.actions=actions;this.approvals=approvals;this.vault=vault;
    }
    private Row source(Actor a,long rid,boolean owner) {
        Row rev=assets.revision(a.tenant(),rid,true);
        Row asset=assets.get(a,rev.n("assetId"),true);
        if(owner) assets.requireOwner(a,asset);
        AssetAccess.editable(asset);
        check(rev.get("endsAt")==null||db.now().isBefore(rev.instant("endsAt")),"该源稿已过有效期");
        if(!vault.available(a.tenant(),rev.n("readingId"),null) || assets.disabled(a.tenant(),rid,rev.s("language"),rev.n("readingId")))
            throw conflict("FILE_UNAVAILABLE","源稿阅读件不可用");
        return rev.with("title",asset.s("title"),"departmentId",asset.n("departmentId"),"ownerId",asset.n("ownerId"),"level",asset.s("level"));
    }
    public Row submit(Actor a,long rid,Submit in) {
        return actions.run(a,"source.submit."+rid,in,()->{
            Row rev=source(a,rid,true);
            if(rev.is("status","REVIEW")) return db.one("""
               SELECT id,status FROM approval WHERE tenant_id=? AND type='SOURCE' AND target_id=? AND applicant_id=? AND status='PENDING'
               """,a.tenant(),rid,a.id());
            check(rev.is("status","FROZEN"),"仅可送审冻结稿，退回后请新建修订");
            vault.verifyWorkFiles(a.tenant(),rid);
            Row frozen=db.parse(rev.s("frozenSnapshot"),Row.class);
            Row meta=db.parse(db.json(frozen.get("asset")),Row.class);
            check(meta.n("departmentId")==rev.n("departmentId")&&meta.is("level",rev.s("level")),"资产归属或密级已改变，请重新冻结修订");
            long approval=approvals.open(a,"SOURCE",rid,rev.n("assetId"),rid,in.reviewerId,
                rev.s("title")+" · V"+rev.n("number")+" 技术审核",in.note,frozen);
            changed(db.update("UPDATE revision SET status='REVIEW',updated_at=?,version=version+1 WHERE tenant_id=? AND id=? AND status='FROZEN'",
                db.now(),a.tenant(),rid));
            actions.log(a,"ASSET",rev.n("assetId"),"提交技术审核","V"+rev.n("number")+" · 审批 "+approval,null);
            return Row.id(approval).with("status","PENDING");
        });
    }
    public Row assign(Actor a,long rid,Assign in) {
        return actions.run(a,"translation.assign."+rid,in,()->{
            long t=a.tenant();
            Row rev=source(a,rid,true);
            check(rev.is("status","APPROVED"),"请先通过技术审核");
            String language=required(in.language,16,"目标语种");
            assets.language(t,language);
            check(!rev.s("language").equalsIgnoreCase(language),"源语种无需重复翻译");
            Row existing=db.find("SELECT id,status FROM translation WHERE tenant_id=? AND revision_id=? AND language=? FOR UPDATE",t,rid,language);
            if(existing!=null && !existing.is("status","DISABLED")) return existing.with("existing",true);
            validateAssignment(a,rev,in.translatorId,in.proofreaderId,in.dueAt);
            String note=limited(in.note,1000,"术语说明");
            Row ref=reference(t,rev,language,in);
            long id;
            if(existing==null) id=db.insert("""
                INSERT INTO translation(tenant_id,revision_id,language,translator_id,proofreader_id,due_at,note,created_at)
                VALUES(?,?,?,?,?,?,?,?)
                """,t,rid,language,in.translatorId,in.proofreaderId,in.dueAt,note,db.now());
            else {
                id=existing.id();
                changed(db.update("""
                    UPDATE translation SET status='OPEN',reading_id=NULL,draft_id=NULL,draft_note=NULL,
                      reference_task_id=NULL,reference_number=NULL,translator_id=?,proofreader_id=?,due_at=?,note=?,version=version+1
                    WHERE tenant_id=? AND id=? AND status='DISABLED'
                    """,in.translatorId,in.proofreaderId,in.dueAt,note,t,id));
            }
            if(ref!=null) {
                changed(db.update("""
                    UPDATE translation SET draft_id=?,reference_task_id=?,reference_number=?
                    WHERE tenant_id=? AND id=? AND status='OPEN' AND draft_id IS NULL
                    """,ref.n("readingId"),ref.id(),ref.n("number"),t,id));
                actions.log(a,"TRANSLATION",id,"复制译稿为参考草稿","V"+ref.n("revisionNo")+" · "+language+" 第 "+
                    ref.n("number")+" 稿 → V"+rev.n("number")+" · 需重新校对",null);
            }
            actions.notify(t,in.translatorId,"新翻译任务",rev.s("title")+" · V"+rev.n("number")+" / "+language,
                "/translations?task="+id,"translation:"+id+":"+a.request());
            actions.log(a,"ASSET",rev.n("assetId"),"指派翻译","V"+rev.n("number")+" · "+language+" · 任务 "+id,null);
            return Row.id(id).with("existing",false);
        });
    }
    private Row reference(long t,Row rev,String language,Assign in) {
        if(in.referenceTaskId()==null && in.referenceNumber()==null)return null;
        check(in.referenceTaskId()!=null&&in.referenceNumber()!=null,"请明确选择参考语种稿的任务及稿次");
        Row ref=db.find("""
            SELECT tr.id,tr.reading_id,tr.number,tr.status,r.number revision_no FROM translation tr
            JOIN revision r ON r.tenant_id=tr.tenant_id AND r.id=tr.revision_id
            WHERE tr.tenant_id=? AND tr.id=? AND tr.language=? AND r.asset_id=? AND r.number<? AND r.status='APPROVED'
            FOR UPDATE
            """,t,in.referenceTaskId(),language,rev.n("assetId"),rev.n("number"));
        check(ref!=null,"只能选择同一资产、同一语种、较早源版的已校对译稿");
        if(ref.n("number")!=in.referenceNumber()||!ref.is("status","APPROVED")
            ||!assets.referenceAvailable(t,Row.of("referenceTaskId",ref.id(),"referenceNumber",ref.n("number")),ref.n("readingId"))
            ||!vault.available(t,ref.n("readingId"),null))throw stale();
        return ref;
    }
    private void validateAssignment(Actor a,Row rev,long translator,long proofreader,Instant dueAt) {
        check(translator!=proofreader,"译者和校对人须为不同人员");
        check(dueAt!=null&&dueAt.isAfter(db.now()),"请选择将来的截止时间");
        access.assignee(a,translator,"translate",rev.n("departmentId"));
        access.assignee(a,proofreader,"proofread",rev.n("departmentId"));
    }

    public Row reassign(Actor a,long id,Reassign in) {
        return actions.run(a,"translation.reassign."+id,in,()->{
            long t=a.tenant();
            Row tr=db.one("SELECT * FROM translation WHERE tenant_id=? AND id=? FOR UPDATE",t,id);
            Row rev=source(a,tr.n("revisionId"),true);
            check(rev.is("status","APPROVED")&&tr.is("status","OPEN","RETURNED"),"仅待翻译或已退回任务可改派，待校对请在审批中心处理");
            if(tr.n("version")!=in.version())throw stale();
            String reason=required(in.reason(),500,"改派原因");
            validateAssignment(a,rev,in.translatorId(),in.proofreaderId(),in.dueAt());
            check(tr.n("translatorId")!=in.translatorId()||tr.n("proofreaderId")!=in.proofreaderId(),"请选择接替的译员或校对人");
            changed(db.update("""
                UPDATE translation SET translator_id=?,proofreader_id=?,due_at=?,version=version+1
                WHERE tenant_id=? AND id=? AND version=? AND status IN ('OPEN','RETURNED')
                """,in.translatorId(),in.proofreaderId(),in.dueAt(),t,id,in.version()));
            actions.log(a,"TRANSLATION",id,"改派翻译任务",
                "译员 "+tr.n("translatorId")+" → "+in.translatorId()+" · 校对 "+tr.n("proofreaderId")+" → "+in.proofreaderId()
                +" · 截止 "+tr.instant("dueAt")+" → "+in.dueAt(),reason);
            actions.notify(t,in.translatorId(),"翻译任务已改派",rev.s("title")+" · V"+rev.n("number")+" / "+tr.s("language"),
                "/translations?task="+id,"handover:"+id+":"+in.version());
            return Row.id(id).with("version",in.version()+1);
        });
    }
    public Row translate(Actor a,long id,TranslationInput in,boolean draft) {
        return actions.run(a,(draft?"translation.draft.":"translation.submit.")+id,in,()->{
            long t=a.tenant();
            Row tr=db.one("SELECT * FROM translation WHERE tenant_id=? AND id=? FOR UPDATE",t,id);
            allow(a.id()==tr.n("translatorId"));
            Row rev=source(a,tr.n("revisionId"),false);
            a.require("translate",rev.n("departmentId"));
            check(rev.is("status","APPROVED")&&tr.is("status","OPEN","RETURNED"),"当前任务不能提交译稿");
            if(in.version()==null||in.version()!=tr.n("version"))throw stale();
            assets.language(t,tr.s("language"));
            if(!assets.referenceAvailable(t,tr,in.fileId))
                throw conflict("FILE_UNAVAILABLE","参考译稿已停用，请以新源稿为准上传新的译文");
            Row file=vault.bind(a,in.fileId,true,tr.n("draftId")==in.fileId||tr.n("readingId")==in.fileId);
            check(vault.available(t,in.fileId,null)&&!assets.disabled(t,rev.id(),tr.s("language"),in.fileId),"译文阅读件已停用或不可用");
            String note=limited(in.note,1000,"译者说明");
            if(draft) {
                changed(db.update("UPDATE translation SET draft_id=?,draft_note=?,version=version+1 WHERE tenant_id=? AND id=?",in.fileId,note,t,id));
                return actions.record(a,"TRANSLATION",id,"保存翻译草稿",tr.s("language"));
            }
            long number=tr.n("number")+1;
            db.update("""
                INSERT INTO translation_revision(tenant_id,translation_id,number,file_id,author_id,note,created_at)
                VALUES(?,?,?,?,?,?,?)
                """,t,id,number,in.fileId,a.id(),note,db.now());
            changed(db.update("""
                UPDATE translation SET number=?,reading_id=?,status='REVIEW',draft_id=NULL,draft_note=NULL,version=version+1 WHERE tenant_id=? AND id=?
                """,number,in.fileId,t,id));
            Row snapshot=Row.of("source",vault.ref(t,rev.n("readingId")),"reading",file,"language",tr.s("language"),
                "departmentId",rev.n("departmentId"),"level",rev.s("level"),
                "number",number,"revisionNo",rev.n("number"),"note",note,"terminology",tr.s("note"));
            if(tr.get("referenceTaskId")!=null)snapshot.with("referenceTaskId",tr.n("referenceTaskId"),
                "referenceNumber",tr.n("referenceNumber"),"referenceRevisionNo",referenceRevision(t,tr));
            long approval=approvals.open(a,"TRANSLATION",id,rev.n("assetId"),rev.id(),tr.n("proofreaderId"),
                rev.s("title")+" · V"+rev.n("number")+" "+tr.s("language")+" 校对",note,snapshot);
            actions.log(a,"ASSET",rev.n("assetId"),"提交译稿校对",tr.s("language")+" · 第 "+number+" 稿",null);
            return Row.id(approval).with("number",number,"status","PENDING");
        });
    }
    private long referenceRevision(long t,Row task) {
        return db.count("""
            SELECT r.number FROM translation tr JOIN revision r ON r.tenant_id=tr.tenant_id AND r.id=tr.revision_id
            WHERE tr.tenant_id=? AND tr.id=?
            """,t,task.n("referenceTaskId"));
    }
    @SuppressWarnings("unchecked")
    public Row translations(Actor a,String q,String status,Long id,int page,int size) {
        allow(a.has("author")||a.has("translate")||a.has("proofread")||a.has("distribute"));
        var args=new ArrayList<Object>(List.of(a.tenant(),Db.like(q)));
        StringBuilder sql=new StringBuilder(AssetQuery.TR_FROM+" WHERE tr.tenant_id=? AND x.title LIKE ? AND (false");
        for(String role:List.of("author","translate","proofread","distribute")) {
            var scope=a.scope(role);
            if(scope.isEmpty())continue;
            sql.append(" OR (");
            if(role.equals("distribute")) sql.append("x.status='ACTIVE'");
            else {
                sql.append(switch(role){case "author"->"x.owner_id=?";case "translate"->"tr.translator_id=?";default->"tr.proofreader_id=?";});
                args.add(a.id());
            }
            if(!scope.contains(0L)){sql.append(" AND x.department_id IN ").append(Db.marks(scope));args.addAll(scope);}
            sql.append(")");
        }
        sql.append(")");
        if(!status.isBlank()){sql.append(" AND tr.status=?");args.add(status);}
        if(id!=null){sql.append(" AND tr.id=?");args.add(id);}
        Row result=db.page(AssetQuery.TR_FIELDS+"""
            ,x.department_id,x.owner_id,tr.draft_id,tr.draft_note,x.status asset_status,tr.reference_task_id,tr.reference_number,
             (SELECT count(*) FROM delivery de WHERE de.tenant_id=tr.tenant_id AND de.revision_id=tr.revision_id
               AND de.language=tr.language AND de.status='HELD') affected,
             (SELECT ap.opinion FROM approval ap WHERE ap.tenant_id=tr.tenant_id AND ap.type='TRANSLATION'
               AND ap.target_id=tr.id AND ap.status='RETURNED' ORDER BY round DESC LIMIT 1) last_opinion
            """,sql.toString(),"tr.id DESC",args,page,size);
        for(Row tr:(List<Row>)result.get("items")) {
            long dept=tr.n("departmentId");
            boolean translator=a.id()==tr.n("translatorId")&&a.can("translate",dept);
            boolean show=translator || a.id()==tr.n("proofreaderId")&&a.can("proofread",dept)
                || a.id()==tr.n("ownerId")&&a.can("author",dept);
            if(tr.get("referenceTaskId")!=null && show) {
                tr.put("referenceRevisionNo",referenceRevision(a.tenant(),tr));
                for(String key:List.of("draftId","readingId"))
                    if(tr.get(key)!=null&&!assets.referenceAvailable(a.tenant(),tr,tr.n(key))) {
                        tr.put(key,null);
                        tr.put("referenceBlocked",true);
                    }
            }
            tr.remove("referenceTaskId");
            if(!show)tr.remove("referenceNumber");
            query.files(a.tenant(),tr,show&&!tr.is("status","DISABLED"));
            boolean mayReassign=a.id()==tr.n("ownerId")&&a.can("author",dept)&&tr.is("assetStatus","ACTIVE")&&tr.is("status","OPEN","RETURNED");
            tr.with("draft",translator?vault.ref(a.tenant(),tr.nullable("draftId")):null,"canReassign",mayReassign).without("draftId","ownerId");
            if(!translator) tr.without("draftNote");
        }
        return result;
    }
    @Override public boolean handles(String type){return type.equals("SOURCE")||type.equals("TRANSLATION");}
    @Override public String apply(Actor a,Row p,Row snap,String status,boolean confirmed) {
        long t=a.tenant(),target=p.n("targetId"),rid=p.n("revisionId");
        Row asset=assets.get(a,p.n("assetId"),true);
        Row rev=assets.revision(t,rid,true);
        boolean approve=status.equals("APPROVED");
        if(approve) {
            AssetAccess.editable(asset);
            if(p.is("type","SOURCE")) check(db.count("""
                SELECT count(*) FROM annotation WHERE tenant_id=? AND revision_id=? AND required=1 AND resolved=0
                """,t,rid)==0,"请先处理该修订中的必改意见，再通过技术审核");
            if(rev.get("endsAt")!=null && !db.now().isBefore(rev.instant("endsAt"))) status="STALE";
            Row file=db.parse(db.json(snap.get("reading")),Row.class);
            if(!vault.available(t,file.id(),file.s("sha256")) || assets.disabled(t,rid,snap.s("language"),file.id())) status="STALE";
            if(p.is("type","SOURCE")) {
                if(!status.equals("STALE"))vault.verifyWorkFiles(t,rid);
                Row meta=db.parse(db.json(snap.get("asset")),Row.class);
                if(file.id()!=rev.n("readingId")||asset.n("departmentId")!=meta.n("departmentId")||!asset.is("level",meta.s("level"))
                    || asset.n("ownerId")!=p.n("applicantId")) status="STALE";
            } else if(!assets.referenceAvailable(t,snap,file.id())||!vault.available(t,rev.n("readingId"),null)||assets.disabled(t,rid,rev.s("language"),rev.n("readingId"))
                ||snap.get("departmentId")!=null&&(asset.n("departmentId")!=snap.n("departmentId")||!asset.is("level",snap.s("level")))) status="STALE";
        }
        if(p.is("type","SOURCE")) {
            String next=switch(status){case "APPROVED"->"APPROVED";case "CANCELLED"->"FROZEN";default->"RETURNED";};
            changed(db.update("UPDATE revision SET status=?,updated_at=?,version=version+1 WHERE tenant_id=? AND id=? AND status='REVIEW'",
                next,db.now(),t,target));
        } else {
            String next=switch(status){case "APPROVED"->"APPROVED";case "CANCELLED"->"OPEN";default->"RETURNED";};
            changed(db.update("UPDATE translation SET status=?,version=version+1 WHERE tenant_id=? AND id=? AND status='REVIEW' AND number=?",
                next,t,target,snap.n("number")));
            if(next.equals("APPROVED")) {
                actions.notify(t,asset.n("ownerId"),"译文校对通过",p.s("title"),"/assets/"+asset.id(),"tr-approved:"+p.id());
                for(Row b:db.all("""
                    SELECT DISTINCT b.id,b.creator_id FROM delivery d JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id
                    WHERE d.tenant_id=? AND d.revision_id=? AND d.language=? AND d.status='HELD' AND b.followup='OPEN'
                    """,t,rid,snap.s("language"))) {
                    actions.notify(t,b.n("creatorId"),"有暂缓译文可复核","请核对名单并单独申请补发","/distribution/batches/"+b.id(),"supplement:"+p.id()+":"+b.id());
                }
            }
        }
        actions.log(a,"ASSET",asset.id(),p.is("type","SOURCE")?"技术审核":"语种校对","审批 "+p.id()+" · "+status,null);
        return status;
    }
}
