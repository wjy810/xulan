package cn.xulan.asset;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.stereotype.Service;

import static cn.xulan.core.Failure.*;

/** Work files are deliberately independent of distribution grants. */
@Service
public class AssetAccess {
    public record Rights(boolean owner,boolean shared,boolean comment,boolean edit,boolean download,boolean distribute,boolean assigned) {
        public boolean visible() { return owner||shared||distribute||assigned; }
        public boolean work() { return owner||shared; }
    }

    private final Db db;
    public AssetAccess(Db db){this.db=db;}

    public Row get(Actor a,long id,boolean lock) {
        return db.one("SELECT * FROM asset WHERE tenant_id=? AND id=?"+(lock?" FOR UPDATE":""),a.tenant(),id);
    }
    public Row revision(long tenant,long id,boolean lock) {
        return db.one("SELECT * FROM revision WHERE tenant_id=? AND id=?"+(lock?" FOR UPDATE":""),tenant,id);
    }
    public Rights rights(Actor a,Row asset) {
        long t=a.tenant(),id=asset.id(),dept=asset.n("departmentId");
        boolean owner=asset.n("ownerId")==a.id() && a.can("author",dept);
        Row share=asset.is("status","ARCHIVED")?null:db.find("""
            SELECT * FROM collaboration WHERE tenant_id=? AND asset_id=? AND member_id=?
             AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at>?)
            """,t,id,a.id(),db.now());
        boolean distribute=a.can("distribute",dept) && asset.is("status","ACTIVE") &&
            db.count("SELECT count(*) FROM revision WHERE tenant_id=? AND asset_id=? AND status='APPROVED'",t,id)>0;
        boolean assigned=a.can("review",dept) && db.count("""
            SELECT count(*) FROM approval WHERE tenant_id=? AND asset_id=? AND type='SOURCE' AND reviewer_id=? AND status='PENDING'
            """,t,id,a.id())>0;
        return new Rights(owner,share!=null,owner || share!=null && share.yes("canComment"),
            owner||share!=null && share.yes("canEdit"),owner||share!=null && share.yes("canDownload"),distribute,assigned);
    }
    public boolean assigned(Actor a,Row revision) {
        return db.count("""
            SELECT count(*) FROM approval WHERE tenant_id=? AND revision_id=? AND type='SOURCE' AND reviewer_id=? AND status='PENDING'
            """,a.tenant(),revision.id(),a.id())>0;
    }
    public void requireOwner(Actor a,Row asset) {
        allow(asset.n("ownerId")==a.id() && a.can("author",asset.n("departmentId")));
    }
    public static void editable(Row asset) {check(asset.is("status","ACTIVE"),"归档资料不能直接修改");}
    public void dictionary(long t,String kind,Long id) {
        check(id!=null && db.count("SELECT count(*) FROM dictionary WHERE tenant_id=? AND kind=? AND id=? AND active=1",t,kind,id)>0,
            "请选择有效的"+switch(kind){case "departments"->"部门";case "categories"->"分类";case "devices"->"设备";default->"字典值";});
    }
    public void language(long t,String lang) {
        check(lang!=null && db.count("""
           SELECT count(*) FROM dictionary d JOIN tenant t ON t.id=d.tenant_id
           WHERE d.tenant_id=? AND d.kind='languages' AND d.code=? AND d.active=1
           AND JSON_CONTAINS(t.languages,JSON_QUOTE(d.code))
           """,t,lang)>0,"请选择有效的工作语言");
    }
    public boolean disabled(long t,long revision,String language,long file) {
        return db.count("SELECT count(*) FROM disabled_file WHERE tenant_id=? AND revision_id=? AND language=? AND file_id=?",
            t,revision,language,file)>0;
    }
    public record WorkSources(Rights rights,boolean reviewer,boolean languageTask) {
        public boolean read(){return rights.work() || reviewer || languageTask;}
        public boolean comment(){return rights.comment() || reviewer;}
    }
    public WorkSources sources(Actor a,Row asset,Row rev) {
        Rights r=rights(a,asset);
        return new WorkSources(r,r.assigned() && assigned(a,rev),languageTask(a,asset,rev.id()));
    }
    private boolean languageTask(Actor a,Row asset,long revisionId) {
        long dept=asset.n("departmentId");
        if(!a.can("translate",dept)&&!a.can("proofread",dept))return false;
        return asset.is("status","ACTIVE") && db.count("""
          SELECT count(*) FROM translation WHERE tenant_id=? AND revision_id=? AND status<>'DISABLED' AND
          (translator_id=? OR proofreader_id=?)
          """,a.tenant(),revisionId,a.can("translate",dept)?a.id():0,a.can("proofread",dept)?a.id():0)>0;
    }
    public void file(Actor a,long file,Long revisionId,String purpose,boolean download) {
        long t=a.tenant();
        if(revisionId==null) {
            allow(a.mayUpload());
            allow(db.count("SELECT count(*) FROM upload WHERE tenant_id=? AND member_id=? AND id=? AND status='READY'",t,a.id(),file)>0);
            return;
        }
        Row rev=revision(t,revisionId,false);
        Row asset=get(a,rev.n("assetId"),false);
        WorkSources work=sources(a,asset,rev);
        Rights r=work.rights();
        boolean reviewer=work.reviewer();
        long dept=asset.n("departmentId");
        boolean languageTask=work.languageTask();
        switch(purpose) {
            case "READ" -> {
                allow(rev.n("readingId")==file && work.read());
                allow(!disabled(t,revisionId,rev.s("language"),file));
            }
            case "SOURCE" -> allow(rev.n("sourceId")==file && (r.owner() || r.shared()&&r.download() || reviewer));
            case "ATTACHMENT" -> allow((r.download()||reviewer) && db.count(
                    "SELECT count(*) FROM revision_attachment WHERE tenant_id=? AND revision_id=? AND upload_id=?",
                    t,revisionId,file)==1);
            case "TRANSLATION" -> {
                allow(db.all("SELECT * FROM translation WHERE tenant_id=? AND revision_id=? AND (reading_id=? OR draft_id=?) AND status<>'DISABLED'",
                    t,revisionId,file,file).stream().anyMatch(tr->!disabled(t,revisionId,tr.s("language"),file)
                    && referenceAvailable(t,tr,file)
                    && (languageTask && tr.n("translatorId")==a.id() && a.can("translate",dept)
                     || tr.n("readingId")==file && (r.owner()||languageTask && tr.n("proofreaderId")==a.id() && a.can("proofread",dept)))));
            }
            default -> throw bad("未知文件用途");
        }
        if(download) allow(r.download());
    }
    /** Until independently approved, a reference remains subject to withdrawal of its original. */
    public boolean referenceAvailable(long tenant,Row task,long file) {
        if(task.get("referenceTaskId")==null || task.is("status","APPROVED"))return true;
        Row ref=db.one("""
            SELECT v.file_id,old.revision_id,old.language,old.status,old.number,old.reading_id
            FROM translation_revision v JOIN translation old ON old.tenant_id=v.tenant_id AND old.id=v.translation_id
            WHERE v.tenant_id=? AND v.translation_id=? AND v.number=?
            """,tenant,task.n("referenceTaskId"),task.n("referenceNumber"));
        return ref.n("fileId")!=file || ref.is("status","APPROVED") && ref.n("number")==task.n("referenceNumber")
            && ref.n("readingId")==file && !disabled(tenant,ref.n("revisionId"),ref.s("language"),file);
    }
    public String visibleSql(Actor a,List<Object> args) {
        StringBuilder where=new StringBuilder("(");
        where.append("EXISTS (SELECT 1 FROM collaboration c WHERE c.tenant_id=x.tenant_id AND c.asset_id=x.id AND c.member_id=? AND c.revoked_at IS NULL AND x.status='ACTIVE' AND (c.expires_at IS NULL OR c.expires_at>?))");
        args.add(a.id()); args.add(db.now());
        if(a.has("author")) {
            where.append(" OR (x.owner_id=?");
            args.add(a.id());
            scope(a,"author",where,args);
            where.append(")");
        }
        if(a.has("distribute")) {
            where.append(" OR (x.status='ACTIVE' AND EXISTS(SELECT 1 FROM revision rv WHERE rv.tenant_id=x.tenant_id AND rv.asset_id=x.id AND rv.status='APPROVED')");
            scope(a,"distribute",where,args);
            where.append(")");
        }
        if(a.has("review")) {
            where.append(" OR (EXISTS(SELECT 1 FROM approval p WHERE p.tenant_id=x.tenant_id AND p.asset_id=x.id AND p.type='SOURCE' AND p.status='PENDING' AND p.reviewer_id=?)");
            args.add(a.id()); scope(a,"review",where,args);
            where.append(")");
        }
        return where.append(")").toString();
    }
    // A reviewer may see only the submitted draft. A distributor may see approved revisions only.
    public String visibleRevisionSql(Actor a,List<Object> args) {
        return visibleRevisionSql(a,args,true);
    }
    public String visibleRevisionSql(Actor a,List<Object> args,boolean includeDistribution) {
        return visibleRevisionSql(a,args,includeDistribution,false);
    }
    public String visibleFileSql(Actor a,List<Object> args,boolean original) {
        return visibleRevisionSql(a,args,false,original);
    }
    private String visibleRevisionSql(Actor a,List<Object> args,boolean includeDistribution,boolean original) {
        var where=new StringBuilder("(EXISTS (SELECT 1 FROM collaboration c WHERE c.tenant_id=x.tenant_id AND c.asset_id=x.id "+
            "AND x.status='ACTIVE' AND c.member_id=? AND c.revoked_at IS NULL AND (c.expires_at IS NULL OR c.expires_at>?)"+
            (original?" AND c.can_download=1":"")+")");
        args.add(a.id());args.add(db.now());
        if(a.has("author")) {
            where.append(" OR (x.owner_id=?");args.add(a.id());
            scope(a,"author",where,args);where.append(")");
        }
        if(includeDistribution && a.has("distribute")) {
            where.append(" OR (x.status='ACTIVE' AND rv.status='APPROVED'");
            scope(a,"distribute",where,args);where.append(")");
        }
        if(a.has("review")) {
            where.append(" OR (EXISTS(SELECT 1 FROM approval ap WHERE ap.tenant_id=x.tenant_id AND ap.revision_id=rv.id "+
                "AND ap.type='SOURCE' AND ap.status='PENDING' AND ap.reviewer_id=?)");
            args.add(a.id());scope(a,"review",where,args);where.append(")");
        }
        return where.append(")").toString();
    }
    public static void scope(Actor a,String action,StringBuilder where,List<Object> args) {
        if(!a.scope(action).contains(0L)) {
            where.append(" AND x.department_id IN ").append(Db.marks(a.scope(action)));
            args.addAll(a.scope(action));
        }
    }
}
