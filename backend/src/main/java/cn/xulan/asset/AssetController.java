package cn.xulan.asset;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import static cn.xulan.asset.AssetService.*;
import static cn.xulan.core.Failure.*;

@RestController
@RequestMapping("/api")
public class AssetController {
    private final AssetQuery query;
    private final AssetService assets;
    private final AssetAccess access;
    private final Actions actions;
    private final Db db;
    private final AssetOrganizer organizer;
    private final AssetImpact impacts;
    public AssetController(AssetQuery query,AssetService assets,AssetAccess access,Actions actions,Db db,AssetOrganizer organizer,AssetImpact impacts) {
        this.impacts=impacts;
        this.organizer=organizer;
        this.query=query;this.assets=assets;this.access=access;this.actions=actions;this.db=db;
    }
    @GetMapping("/assets") public Row list(Actor a,@RequestParam(defaultValue="1") int page,
            @RequestParam(required=false) java.time.Instant updatedFrom,@RequestParam(required=false) java.time.Instant updatedTo,
            @RequestParam(defaultValue="20") int size,@RequestParam Map<String,String> params) {
        var p=new Row();
        params.forEach((k,v)->{if(!v.isBlank()) p.put(k,v);});
        try {
            return query.list(a,new AssetQuery.Filters(p.s("q"),p.s("type"),p.nullable("deviceId"),p.nullable("categoryId"),
                p.s("status"),p.s("tag"),p.nullable("ownerId"),p.s("language"),p.yes("mine"),p.nullable("folderId"),p.nullable("departmentId"),
                p.s("revisionStatus"),updatedFrom,updatedTo,p.yes("thumbnails")),page,size,false);
        } catch(NumberFormatException e) { throw bad("筛选条件有误"); }
    }
    @GetMapping("/assets/{id}") public Row details(Actor a,@PathVariable long id){return query.detail(a,id);}
    @GetMapping("/assets/{id}/workload") public Row workload(Actor a,@PathVariable long id){return impacts.workload(a,id);}
    @PostMapping("/assets/{id}/impact") public Row impact(Actor a,@PathVariable long id,@RequestBody AssetInput in){
        return impacts.preview(a,id,in);
    }
    @PostMapping("/assets/organize-preview") public Row preview(Actor a,@RequestBody AssetOrganizer.Command in) {
        return organizer.organize(a,in,false);
    }
    @PostMapping("/assets/organize") public Row organize(Actor a,@RequestBody AssetOrganizer.Command in) {
        return actions.run(a,"assets.organize",in,()->organizer.organize(a,in,true));
    }
    @PostMapping({"/assets","/assets/{id}"}) public Row save(Actor a,@PathVariable(required=false) Long id,@RequestBody AssetInput in) {
        return actions.run(a,"asset.save."+id,in,()->assets.save(a,id,in));
    }
    @PostMapping("/assets/{id}/revisions") public Row create(Actor a,@PathVariable long id,@RequestBody RevisionInput in) {
        return actions.run(a,"revision.create."+id,in,()->assets.revision(a,id,null,in));
    }
    @PostMapping("/revisions/{id}") public Row update(Actor a,@PathVariable long id,@RequestBody RevisionInput in) {
        return actions.run(a,"revision.save."+id,in,()->assets.revision(a,access.revision(a.tenant(),id,false).n("assetId"),id,in));
    }
    public record Version(long version) {}
    @PostMapping("/revisions/{id}/freeze") public Row freeze(Actor a,@PathVariable long id,@RequestBody Version in) {
        return actions.run(a,"revision.freeze."+id,in,()->assets.freeze(a,id,in.version));
    }
    @PostMapping("/assets/{id}/transfer") public Row transfer(Actor a,@PathVariable long id,@RequestBody Transfer in) {
        return actions.run(a,"asset.transfer."+id,in,()->assets.transfer(a,id,in));
    }
    public record Reason(String reason) {}
    @PostMapping("/assets/{id}/{action:archive|restore}") public Row archive(Actor a,@PathVariable long id,@PathVariable String action,@RequestBody Reason in) {
        return actions.run(a,"asset."+action+"."+id,in,()->assets.archive(a,id,action.equals("restore"),in.reason));
    }
    @PostMapping("/assets/{id}/shares") public Row share(Actor a,@PathVariable long id,@RequestBody Share in) {
        return actions.run(a,"share."+id,in,()->assets.share(a,id,in));
    }
    @PostMapping("/shares/{id}/revoke") public Row revoke(Actor a,@PathVariable long id,@RequestBody Reason in) {
        return actions.run(a,"share.revoke."+id,in,()->assets.revoke(a,id,in.reason));
    }
    @PostMapping("/assets/{id}/comments") public Row comment(Actor a,@PathVariable long id,@RequestBody Comment in) {
        return actions.run(a,"comment."+id,in,()->assets.comment(a,id,in));
    }
    public record Resolve(boolean resolved) {}
    @PostMapping("/comments/{id}/resolve") public Row resolve(Actor a,@PathVariable long id,@RequestBody Resolve in) {
        return actions.run(a,"comment.resolve."+id,in,()->assets.resolve(a,id,in.resolved));
    }
    public record Folder(String name,Long parentId) {}
    public record FolderItem(long assetId,boolean remove) {}
    @GetMapping("/folders") public List<Row> folders(Actor a) {
        return db.all("SELECT id,name,parent_id FROM personal_folder WHERE tenant_id=? AND member_id=? ORDER BY name,id",a.tenant(),a.id());
    }
    private Row folder(Actor a,long id) {
        return db.one("SELECT * FROM personal_folder WHERE tenant_id=? AND member_id=? AND id=? FOR UPDATE",a.tenant(),a.id(),id);
    }
    @PostMapping({"/folders","/folders/{id}"}) public Row saveFolder(Actor a,@PathVariable(required=false) Long id,@RequestBody Folder in) {
        return actions.run(a,"folder.save."+id,in,()->{
            long t=a.tenant(),m=a.id(),parent=in.parentId==null?0:in.parentId;
            String name=required(in.name,100,"文件夹名");
            db.one("SELECT id FROM member WHERE tenant_id=? AND id=? FOR UPDATE",t,m);
            for(long p=parent;p!=0;p=folder(a,p).n("parentId")) check(id==null||p!=id,"不能移入自身或子文件夹");
            long target;
            if(id==null) target=db.insert("INSERT INTO personal_folder(tenant_id,member_id,parent_id,name) VALUES(?,?,?,?)",t,m,parent,name);
            else {
                target=folder(a,id).id();
                db.update("UPDATE personal_folder SET parent_id=?,name=? WHERE tenant_id=? AND member_id=? AND id=?",parent,name,t,m,id);
            }
            return actions.record(a,"FOLDER",target,"更新个人目录","仅本人可见");
        });
    }
    @PostMapping("/folders/{id}/items") public Row file(Actor a,@PathVariable long id,@RequestBody FolderItem in) {
        return actions.run(a,"folder.file."+id,in,()->{
            folder(a,id);
            if(in.remove) db.update("DELETE FROM folder_item WHERE tenant_id=? AND member_id=? AND folder_id=? AND asset_id=?",a.tenant(),a.id(),id,in.assetId);
            else {
                allow(access.rights(a,access.get(a,in.assetId,false)).work());
                db.update("INSERT INTO folder_item(tenant_id,member_id,folder_id,asset_id) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE asset_id=asset_id",
                     a.tenant(),a.id(),id,in.assetId);
            }
            return actions.record(a,"FOLDER",id,in.remove?"移出个人文件夹":"添加到个人文件夹","资产 "+in.assetId);
        });
    }
    @PostMapping("/folders/{id}/delete") public Row delete(Actor a,@PathVariable long id) {
        return actions.run(a,"folder.delete."+id,id,()->{
            folder(a,id);
            check(db.count("SELECT count(*) FROM personal_folder WHERE tenant_id=? AND member_id=? AND parent_id=?",a.tenant(),a.id(),id)==0
                && db.count("SELECT count(*) FROM folder_item WHERE tenant_id=? AND member_id=? AND folder_id=?",a.tenant(),a.id(),id)==0,"请先移走文件夹中的全部内容");
            db.update("DELETE FROM personal_folder WHERE tenant_id=? AND member_id=? AND id=?",a.tenant(),a.id(),id);
            return actions.record(a,"FOLDER",id,"删除个人文件夹","原资产未变");
        });
    }
}
