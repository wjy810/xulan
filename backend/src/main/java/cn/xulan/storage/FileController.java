package cn.xulan.storage;

import cn.xulan.asset.AssetAccess;
import cn.xulan.core.*;
import java.io.*;
import java.util.*;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class FileController {
    private final Vault vault;
    private final Db db;
    private final AssetAccess access;
    private final Actions actions;
    public FileController(Vault vault,Db db,AssetAccess access,Actions actions) {
        this.vault=vault;this.db=db;this.access=access;this.actions=actions;
    }

    @PostMapping("/files") public Row upload(Actor a,@RequestParam MultipartFile file) {
        return vault.upload(a,file.getOriginalFilename(),file.getSize(),()->{
            try { return file.getInputStream(); } catch(IOException e) {throw new UncheckedIOException(e);}
        });
    }
    @GetMapping("/files") public Row list(Actor a,@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="false") boolean reading,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        Failure.allow(a.has("admin")||a.mayUpload());
        Failure.check(Set.of("","ALL","READY","PROCESSING","FAILED","BOUND","CANCELLED").contains(status),"请选择有效的文件状态");
        var args=new ArrayList<Object>(List.of(a.tenant(),a.id(),Db.like(q)));
        String filter=" FROM upload u LEFT JOIN blob_object b ON b.tenant_id=u.tenant_id AND b.id=u.blob_id "+
            "WHERE u.tenant_id=? AND u.member_id=? AND u.name LIKE ?";
        if(status.isBlank())filter+=" AND u.status IN ('READY','BOUND')";
        else if(!status.equals("ALL")) {filter+=" AND u.status=?";args.add(status);}
        if(reading)filter+=" AND b.previewable=1";
        return db.page("u.id,u.name,COALESCE(b.size,u.input_size) size,b.mime,b.sha256,b.previewable,"+
            "u.created_at,u.updated_at,u.status,u.failure_hint",filter,"u.id DESC",args,page,size);
    }
    @GetMapping("/storage") public Row storage(Actor a) {
        Failure.allow(a.has("admin")||a.mayUpload());
        Row summary=vault.storage(a.tenant());
        if(a.has("admin"))summary.put("failedCount",db.count("SELECT COUNT(*) FROM upload WHERE tenant_id=? AND status='FAILED'",a.tenant()));
        return summary;
    }
    @PostMapping("/files/{id}/discard") public Row discard(Actor a,@PathVariable long id) {
        return actions.run(a,"discard."+id,id,()->vault.discard(a,id));
    }
    @GetMapping("/files/{id}/content") public ResponseEntity<Resource> stream(Actor a,@PathVariable long id,
            @RequestParam(required=false) Long revisionId,@RequestParam(defaultValue="READ") String purpose,
            @RequestParam(defaultValue="false") boolean download,jakarta.servlet.http.HttpServletRequest request){
        access.file(a,id,revisionId,purpose,download);
        var prepared=vault.prepare(a.tenant(),id,download);
        if(!prepared.accepts(request.getHeader("Range")))
            return ResponseEntity.status(416).header("Content-Range","bytes */"+prepared.size()).build();
        access.file(a,id,revisionId,purpose,download);
        if(download && !"HEAD".equals(request.getMethod())) actions.log(a,"FILE",id,"下载工作文件","修订 "+revisionId+" · "+purpose,null);
        return prepared.response();
    }
    @GetMapping("/revisions/{id}/thumbnail") public ResponseEntity<byte[]> thumbnail(Actor a,@PathVariable long id) {
        Row rev=access.revision(a.tenant(),id,false);
        var rights=access.rights(a,access.get(a,rev.n("assetId"),false));
        Failure.allow(rights.work() || rights.assigned() && access.assigned(a,rev));
        if(rev.get("readingId")==null)throw Failure.missing();
        access.file(a,rev.n("readingId"),id,"READ",false);
        return vault.thumbnail(a.tenant(),rev.n("readingId"));
    }
}
