package cn.xulan.asset;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import cn.xulan.storage.Vault;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class AssetService {
    public record AssetInput(String title,String code,String type,Long categoryId,Long departmentId,String level,
                             List<String> tags,String summary,Long version,
                             @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String impactHash,
                             @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String reason) {
        public AssetInput(String title,String code,String type,Long categoryId,Long departmentId,String level,
                          List<String> tags,String summary,Long version) {
            this(title,code,type,categoryId,departmentId,level,tags,summary,version,null,null);
        }
    }
    public record RevisionInput(String language,List<Long> deviceIds,boolean general,String changeNote,Long parentId,
                                Instant startsAt,Instant endsAt,Long sourceId,Long readingId,Long version,
                                @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                                List<Long> attachmentIds) {}
    public record Comment(long revisionId,String body,boolean required,String location,Long parentId) {}
    public record Share(long memberId,boolean comment,boolean edit,boolean download,Instant expiresAt) {}
    public record Transfer(long ownerId,String reason) {}
    private final Db db;
    private final Actions actions;
    private final AssetAccess access;
    private final Access people;
    private final Vault vault;
    private final AssetImpact impacts;
    public AssetService(Db db,Actions actions,AssetAccess access,Access people,Vault vault,AssetImpact impacts) {
        this.impacts=impacts;
        this.db=db;this.actions=actions;this.access=access;this.people=people;this.vault=vault;
    }
    public Row save(Actor a,Long id,AssetInput input) {
        long t=a.tenant();
        Row asset=id==null?null:access.get(a,id,true);
        if(asset!=null) {
            access.requireOwner(a,asset);
            AssetAccess.editable(asset);
            if(input.version==null||input.version!=asset.n("version"))throw stale();
        }
        long department=input.departmentId==null?(asset==null?a.department():asset.n("departmentId")):input.departmentId;
        a.require("author",department);
        String title=required(input.title,120,"资产标题");
        check(input.type!=null && Set.of("MANUAL","POLICY","IMAGE","VIDEO","OTHER").contains(input.type),"请选择资产类型");
        String level=input.level==null?(asset==null?"RESTRICTED":asset.s("level")):input.level;
        check(Set.of("RESTRICTED","INTERNAL").contains(level),"请选择密级");
        access.dictionary(t,"departments",department);
        if(input.categoryId!=null) access.dictionary(t,"categories",input.categoryId);
        List<String> tags=AssetOrganizer.tags(input.tags);
        String summary=limited(input.summary,2000,"说明");
        if(id==null) {
            String code=input.code==null || input.code.isBlank()?"A-"+UUID.randomUUID().toString().substring(0,8).toUpperCase(Locale.ROOT):required(input.code,60,"编号");
            check(code.matches("[\\p{L}0-9_.-]+"),"编号仅允许文字、数字、下划线、点和短横线");
            long created=db.insert("""
                INSERT INTO asset(tenant_id,code,title,type,category_id,owner_id,department_id,level,tags,summary,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """,t,code,title,input.type,input.categoryId,a.id(),department,level,db.json(tags),summary,db.now(),db.now());
            return actions.record(a,"ASSET",created,"创建资产",code+" · "+title).with("code",code,"version",1);
        }
        check(input.code==null || input.code.equals(asset.s("code")),"资产编号不可修改");
        boolean sensitive=AssetImpact.sensitive(asset,department,level);
        int revoked=0;
        String reason=null;
        if(sensitive) {
            Row preview=impacts.measure(a,asset,department,level);
            if(!preview.s("impactHash").equals(input.impactHash))throw stale();
            reason=required(input.reason,500,"归属或密级变更原因");
            revoked=((List<?>)preview.get("revokedShares")).size();
        }
        changed(db.update("""
            UPDATE asset SET title=?,type=?,category_id=?,department_id=?,level=?,tags=?,summary=?,version=version+1,updated_at=?
            WHERE tenant_id=? AND id=? AND version=?
            """,title,input.type,input.categoryId,department,level,db.json(tags),summary,db.now(),t,id,input.version));
        if(sensitive) {
            db.update("UPDATE collaboration SET revoked_at=? WHERE tenant_id=? AND asset_id=? AND revoked_at IS NULL",db.now(),t,id);
        }
        actions.log(a,"ASSET",id,"更新资料",asset.s("title")+" → "+title+" · 部门 "+asset.n("departmentId")+" → "+department+
            " · "+asset.s("level")+" → "+level+" · 收回工作共享 "+revoked+" 项",reason);
        return Row.id(id).with("version",asset.n("version")+1,"revoked",revoked);
    }
    public List<Long> devices(long t,long id) {
        return db.all("SELECT device_id FROM revision_device WHERE tenant_id=? AND revision_id=? ORDER BY device_id",t,id)
            .stream().map(d->d.n("deviceId")).toList();
    }

    public Row revision(Actor a,long assetId,Long revisionId,RevisionInput in) {
        return saveRevision(a,assetId,revisionId,in,null);
    }

    private Row saveRevision(Actor a,long assetId,Long revisionId,RevisionInput in,Row restored) {
        long t=a.tenant();
        Row asset=access.get(a,assetId,true);
        var rights=access.rights(a,asset);
        allow(rights.edit());
        AssetAccess.editable(asset);
        Row current=revisionId==null?null:access.revision(t,revisionId,true);
        if(current!=null) {
            if(current.n("assetId")!=assetId)throw missing();
            if(!current.is("status","DRAFT"))throw new Failure(400,"FROZEN_REVISION","已冻结的稿件不可覆盖，请新建修订");
            if(in.version==null || current.n("version")!=in.version) throw stale();
        }
        Row parent=in.parentId==null?null:access.revision(t,in.parentId,false);
        if(parent!=null) check(parent.n("assetId")==assetId && parent.get("number")!=null,"请选择同一资产已冻结的来源版本");
        // Restoration may use an unnumbered draft. This reference comes only from the locked
        // archive, never from a caller-supplied file or an unnumbered parent.
        Row prior=restored==null?parent:restored;
        String lang=required(in.language,16,"源语种");
        access.language(t,lang);
        String note=limited(in.changeNote,2000,"变更摘要");
        List<Long> deviceIds=in.deviceIds==null?List.of():in.deviceIds.stream().distinct().toList();
        check(!in.general || deviceIds.isEmpty(),"通用资料无需选择设备");
        for(Long d:deviceIds) access.dictionary(t,"devices",d);
        check(in.endsAt==null || in.startsAt==null || in.endsAt.isAfter(in.startsAt),"失效时间需晚于生效时间");
        if(in.sourceId!=null) vault.bind(a,in.sourceId,false,known(in.sourceId,"sourceId",prior,current)&&rights.download());
        if(in.readingId!=null) vault.bind(a,in.readingId,true,known(in.readingId,"readingId",prior,current));
        // A collaborator may edit the visible reading copy without being told the source file ID.
        // An absent hidden field must not silently unbind the owner's source.
        Long sourceId=current!=null && in.sourceId==null && !rights.download()?current.nullable("sourceId"):in.sourceId;
        long id;
        if(current==null) {
            id=db.insert("""
                INSERT INTO revision(tenant_id,asset_id,parent_id,language,general,change_note,starts_at,ends_at,source_id,reading_id,author_id,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,t,assetId,in.parentId,lang,in.general,note,in.startsAt,in.endsAt,in.sourceId,in.readingId,a.id(),db.now(),db.now());
        } else {
            id=current.id();
            changed(db.update("""
                UPDATE revision SET parent_id=?,language=?,general=?,change_note=?,starts_at=?,ends_at=?,source_id=?,reading_id=?,
                version=version+1,updated_at=? WHERE tenant_id=? AND id=? AND version=? AND status='DRAFT'
                """,in.parentId,lang,in.general,note,in.startsAt,in.endsAt,sourceId,in.readingId,db.now(),t,id,in.version));
            db.update("DELETE FROM revision_device WHERE tenant_id=? AND revision_id=?",t,id);
        }
        for(Long d:deviceIds) db.update("INSERT INTO revision_device(tenant_id,revision_id,device_id) VALUES(?,?,?)",t,id,d);
        if(in.attachmentIds!=null) {
            allow(rights.download());
            replaceAttachments(a,id,prior,assetId,in.attachmentIds);
        }
        touch(t,assetId);
        actions.log(a,"ASSET",assetId,current==null?"新增修订草稿":"更新草稿","草稿 "+id+" · "+lang,null);
        return Row.id(id).with("version",current==null?1:current.n("version")+1);
    }
    private void replaceAttachments(Actor a,long id,Row parent,long assetId,List<Long> files) {
        check(files.size()<=20 && files.stream().allMatch(file->file!=null && file>0)
            && new HashSet<>(files).size()==files.size(),"每个修订最多绑定 20 个不同的工作附件");
        long t=a.tenant();
        var previously=vault.attachments(t,id).stream().map(Row::id).toList();
        if(files.equals(previously))return;
        var allowed=new HashSet<>(previously);
        if(parent!=null)vault.attachments(t,parent.id()).forEach(item->allowed.add(item.id()));
        for(Long file:new TreeSet<>(files))vault.bind(a,file,false,allowed.contains(file),"工作附件");
        db.update("DELETE FROM revision_attachment WHERE tenant_id=? AND revision_id=?",t,id);
        int order=0;
        for(Long file:files)db.update("INSERT INTO revision_attachment(tenant_id,revision_id,upload_id,ordinal_no) VALUES(?,?,?,?)",
            t,id,file,order++);
        actions.log(a,"ASSET",assetId,"调整工作附件","草稿 "+id+" · "+previously+" → "+files,null);
    }
    private static boolean known(Long file,String key,Row... references) {
        for(Row row:references) if(row!=null && file.equals(row.nullable(key))) return true;
        return false;
    }
    private void touch(long t,long id) {
        db.update("UPDATE asset SET updated_at=? WHERE tenant_id=? AND id=?",db.now(),t,id);
    }
    public Row freeze(Actor a,long id,long version) {
        long t=a.tenant(),assetId=access.revision(t,id,false).n("assetId");
        Row asset=access.get(a,assetId,true);
        access.requireOwner(a,asset);
        AssetAccess.editable(asset);
        Row rev=access.revision(t,id,true);
        if(!rev.is("status","DRAFT") || rev.n("version")!=version) throw stale();
        check(asset.get("categoryId")!=null,"请先为资产选择主分类");
        check(!rev.s("changeNote").isBlank(),"请填写变更摘要");
        check(rev.get("startsAt")!=null,"请填写拟生效时间");
        check(rev.get("endsAt")==null || rev.instant("endsAt").isAfter(db.now()),"有效期已结束");
        access.language(t,rev.s("language"));
        List<Long> devices=devices(t,id);
        check(rev.yes("general")||!devices.isEmpty(),"设备资料必须指定适用机型");
        for(long device:devices) access.dictionary(t,"devices",device);
        check(db.count("SELECT count(*) FROM annotation WHERE tenant_id=? AND revision_id=? AND required=1 AND resolved=0",t,id)==0,
              "请先解决全部必改意见");
        check(rev.n("readingId")>0 && vault.available(t,rev.n("readingId"),null),"缺少就绪的主阅读件");
        vault.verifyWorkFiles(t,id);
        Row file=vault.ref(t,rev.n("readingId"));
        long number=db.count("SELECT COALESCE(MAX(number),0)+1 FROM revision WHERE tenant_id=? AND asset_id=?",t,assetId);
        Row snapshot=Row.of("asset",asset.only("id","code","title","ownerId","departmentId","level","categoryId"),
            "number",number,"deviceIds",devices,"language",rev.s("language"),"parentId",rev.get("parentId"),
            "changeNote",rev.s("changeNote"),"startsAt",rev.get("startsAt"),"endsAt",rev.get("endsAt"),
            "reading",file,"source",vault.ref(t,rev.nullable("sourceId")),"attachments",vault.attachments(t,id));
        changed(db.update("""
            UPDATE revision SET number=?,status='FROZEN',frozen_snapshot=?,version=version+1,updated_at=?
            WHERE tenant_id=? AND id=? AND version=? AND status='DRAFT'
            """,number,db.json(snapshot),db.now(),t,id,version));
        touch(t,assetId);
        actions.log(a,"ASSET",assetId,"冻结送审稿","V"+number+" · "+rev.s("language")+" · 未发放",null);
        return Row.id(id).with("number",number,"version",version+1);
    }
    public Row transfer(Actor a,long id,Transfer input) {
        Row asset=access.get(a,id,true);
        access.requireOwner(a,asset);
        String reason=required(input.reason,500,"移交原因");
        check(input.ownerId!=a.id(),"请选择其他责任人");
        Actor next=people.assignee(a,input.ownerId,"author",asset.n("departmentId"));
        db.update("UPDATE asset SET owner_id=?,version=version+1,updated_at=? WHERE tenant_id=? AND id=?",next.id(),db.now(),a.tenant(),id);
        for(long person:List.of(a.id(),next.id())) actions.notify(a.tenant(),person,"资料移交","资料责任人已变更","/assets/"+id,"transfer:"+id+":"+asset.n("version"));
        actions.log(a,"ASSET",id,"移交责任人",a.name()+" → "+next.name(),reason);
        return Row.id(id);
    }
    public Row archive(Actor a,long id,boolean restore,String why) {
        long t=a.tenant();
        String reason=required(why,500,restore?"恢复原因":"归档原因");
        Row asset=access.get(a,id,true);
        access.requireOwner(a,asset);
        if(restore) {
            check(asset.is("status","ARCHIVED"),"仅归档资产可恢复");
            db.update("UPDATE asset SET status='ACTIVE',version=version+1,updated_at=? WHERE tenant_id=? AND id=?",db.now(),t,id);
            Row base=db.find("""
                SELECT * FROM revision WHERE tenant_id=? AND asset_id=? AND status='ARCHIVED'
                ORDER BY id DESC LIMIT 1 FOR UPDATE
                """,t,id);
            if(base!=null) {
                Long parent=base.get("number")==null?base.nullable("parentId"):base.nullable("id");
                var draft=saveRevision(a,id,null,new RevisionInput(base.s("language"),devices(t,base.id()),base.yes("general"),
                    base.s("changeNote"),parent,db.now(),null,base.nullable("sourceId"),base.nullable("readingId"),null,
                    vault.attachments(t,base.id()).stream().map(Row::id).toList()),base);
                changed(db.update("UPDATE revision SET restored_from_id=? WHERE tenant_id=? AND id=?",base.id(),t,draft.id()));
            }
        } else {
            AssetAccess.editable(asset);
            Row work=impacts.workload(t,id);
            check(work.yes("canArchive"),String.join("，",db.strings(db.json(work.get("blockers")))));
            db.update("UPDATE asset SET status='ARCHIVED',version=version+1,updated_at=? WHERE tenant_id=? AND id=?",db.now(),t,id);
            db.update("UPDATE collaboration SET revoked_at=? WHERE tenant_id=? AND asset_id=? AND revoked_at IS NULL",db.now(),t,id);
            db.update("UPDATE revision SET archived_from=status,status='ARCHIVED' WHERE tenant_id=? AND asset_id=? AND status<>'ARCHIVED'",t,id);
        }
        actions.log(a,"ASSET",id,restore?"恢复为新草稿":"归档资产",asset.s("code"),reason);
        return Row.id(id);
    }
    public Row share(Actor a,long id,Share in) {
        Row asset=access.get(a,id,true);
        access.requireOwner(a,asset);
        AssetAccess.editable(asset);
        check(in.memberId!=a.id(),"无需与本人共享");
        check(in.expiresAt==null||in.expiresAt.isAfter(db.now()),"请选择未来的截止时间");
        Row member=db.one("SELECT name,department_id FROM member WHERE id=? AND tenant_id=? AND employed=1 AND status='ACTIVE' FOR UPDATE",in.memberId,a.tenant());
        a.require("author",member.n("departmentId"));
        db.update("""
            INSERT INTO collaboration(tenant_id,asset_id,member_id,can_comment,can_edit,can_download,expires_at) VALUES(?,?,?,?,?,?,?)
            ON DUPLICATE KEY UPDATE can_comment=?,can_edit=?,can_download=?,expires_at=?,revoked_at=NULL
            """,a.tenant(),id,in.memberId,in.comment,in.edit,in.download,in.expiresAt,in.comment,in.edit,in.download,in.expiresAt);
        actions.log(a,"ASSET",id,"共享工作文件",member.s("name")+" · 批注 "+in.comment+" · 提交修订 "+in.edit+" · 下载 "+in.download,null);
        return Row.id(db.count("SELECT id FROM collaboration WHERE tenant_id=? AND asset_id=? AND member_id=?",a.tenant(),id,in.memberId));
    }
    public Row revoke(Actor a,long id,String why) {
        long t=a.tenant();
        Row share=db.one("SELECT * FROM collaboration WHERE tenant_id=? AND id=?",t,id);
        long assetId=share.n("assetId");
        access.requireOwner(a,access.get(a,assetId,true));
        changed(db.update("UPDATE collaboration SET revoked_at=? WHERE tenant_id=? AND id=? AND revoked_at IS NULL",db.now(),t,id));
        actions.log(a,"ASSET",assetId,"撤销共享","工作区共享 "+id,required(why,500,"原因"));
        return Row.id(id);
    }
    public Row comment(Actor a,long assetId,Comment in) {
        long t=a.tenant();
        Row asset=access.get(a,assetId,true);
        AssetAccess.editable(asset);
        Row revision=access.revision(t,in.revisionId,true);
        allow(revision.n("assetId")==assetId);
        var work=access.sources(a,asset,revision);
        var rights=work.rights();
        boolean reviewer=work.reviewer();
        allow(work.comment());
        if(in.required) {
            allow(rights.owner()||reviewer);
            check(revision.is("status","DRAFT","REVIEW"),"该修订已锁定，请在新草稿中提出必改意见");
        }
        if(in.parentId!=null) db.one("SELECT id FROM annotation WHERE tenant_id=? AND id=? AND revision_id=?",t,in.parentId,in.revisionId);
        long id=db.insert("""
            INSERT INTO annotation(tenant_id,asset_id,revision_id,author_id,parent_id,body,location,required,created_at)
            VALUES(?,?,?,?,?,?,?,?,?)
            """,t,assetId,in.revisionId,a.id(),in.parentId,required(in.body,2000,"意见"),limited(in.location,100,"位置"),in.required,db.now());
        if(a.id()!=asset.n("ownerId")) actions.notify(t,asset.n("ownerId"),"收到新批注","请核对工作文件中的意见","/assets/"+assetId,"annotation:"+id);
        actions.log(a,"ASSET",assetId,"添加批注","批注 "+id+(in.required?" · 必改":""),null);
        return Row.id(id);
    }
    public Row resolve(Actor a,long id,boolean resolved) {
        long t=a.tenant();
        Row ref=db.one("SELECT asset_id,revision_id FROM annotation WHERE tenant_id=? AND id=?",t,id);
        Row asset=access.get(a,ref.n("assetId"),true);
        AssetAccess.editable(asset);
        Row rev=access.revision(t,ref.n("revisionId"),true);
        Row c=db.one("SELECT * FROM annotation WHERE tenant_id=? AND id=? FOR UPDATE",t,id);
        var r=access.rights(a,asset);
        allow(r.owner() || c.n("authorId")==a.id() && (r.comment() || r.assigned()&&access.assigned(a,rev)));
        if(c.yes("resolved")==resolved)return Row.id(id);
        if(!resolved && c.yes("required")) check(rev.is("status","DRAFT","REVIEW"),"冻结后不能重开必改意见");
        changed(db.update("UPDATE annotation SET resolved=?,resolved_by=?,resolved_at=? WHERE tenant_id=? AND id=?",
            resolved,resolved?a.id():null,resolved?db.now():null,t,id));
        actions.log(a,"ASSET",asset.id(),resolved?"解决批注":"重开批注","批注 "+id,null);
        return Row.id(id);
    }
}
