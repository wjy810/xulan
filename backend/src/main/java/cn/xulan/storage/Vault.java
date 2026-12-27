package cn.xulan.storage;

import cn.xulan.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;
import static cn.xulan.core.Failure.*;
import static cn.xulan.storage.MediaInspector.MB;

@Service
public class Vault {
    public static final String FIELDS="u.id,u.name,b.size,b.mime,b.sha256,b.previewable,u.created_at,u.status";
    public static final String FROM=" FROM upload u JOIN blob_object b ON b.id=u.blob_id AND b.tenant_id=u.tenant_id ";
    private final Db db;
    private final ObjectStore store;
    private final ObjectIntegrity integrity=new ObjectIntegrity(System::nanoTime);
    private final Actions actions;
    private final TransactionTemplate tx;
    public Vault(Db db,ObjectStore store,Actions actions,TransactionTemplate tx) {
        this.db=db;this.store=store;this.actions=actions;this.tx=tx;
    }
    public Row storage(long t) {
        return db.one("""
           SELECT t.capacity,
            (SELECT COALESCE(SUM(b.size),0) FROM blob_object b WHERE b.tenant_id=t.id) used,
            (SELECT COALESCE(SUM(u.reserved),0) FROM upload u WHERE u.tenant_id=t.id) reserved,
            (SELECT COALESCE(SUM(b.size),0) FROM blob_object b WHERE b.tenant_id=t.id AND NOT EXISTS
              (SELECT 1 FROM upload u WHERE u.tenant_id=t.id AND u.blob_id=b.id AND u.status='BOUND')) temporary
           FROM tenant t WHERE t.id=?
           """,t).with("documentLimit",100*MB,"videoLimit",500*MB);
    }
    private void lock(long t) {
        db.one("SELECT id FROM tenant WHERE id=? FOR UPDATE",t);
    }
    private record Reservation(long id,boolean owner,Row result) {}
    private Reservation reserve(Actor a,String name,long size,String digest,String hash) {
        long t=a.tenant();
        lock(t);
        Row completed=actions.completed(a,"file.upload",hash);
        if(completed!=null)return new Reservation(completed.id(),false,completed);
        Row prior=db.find("""
            SELECT id,input_hash,status FROM upload WHERE tenant_id=? AND member_id=? AND request_id=? FOR UPDATE
            """,t,a.id(),a.request());
        if(prior!=null) {
            Actions.sameInput(prior.s("inputHash"),hash);
            if(prior.is("status","PROCESSING"))return new Reservation(prior.id(),false,null);
            check(prior.is("status","FAILED"),"该上传任务已结束，请刷新文件列表");
        }
        boolean duplicate=db.count("SELECT count(*) FROM blob_object WHERE tenant_id=? AND sha256=?",t,digest)>0;
        Row storage=storage(t);
        if(!duplicate && storage.n("used")+storage.n("reserved")+size>storage.n("capacity"))
            throw conflict("QUOTA_EXCEEDED","存储空间不足，请清理未绑定文件或联系管理员");
        if(prior!=null) {
            changed(db.update("""
                UPDATE upload SET reserved=?,status='PROCESSING',failure_hint=NULL,updated_at=?
                WHERE tenant_id=? AND id=? AND status='FAILED'
                """,duplicate?0:size,db.now(),t,prior.id()));
            return new Reservation(prior.id(),true,null);
        }
        long job=db.insert("""
            INSERT INTO upload(tenant_id,member_id,name,input_size,reserved,status,created_at,updated_at,request_id,input_hash)
            VALUES(?,?,?,?,?,'PROCESSING',?,?,?,?)
            """,t,a.id(),name,size,duplicate?0:size,db.now(),db.now(),a.request(),hash);
        return new Reservation(job,true,null);
    }
    // The servlet has already spooled the multipart part. Read that part first so a replay
    // or rejected quota does not create a second large staging file in managed storage.
    private static String copyDigest(Supplier<InputStream> stream,long size,OutputStream target)
        throws IOException,NoSuchAlgorithmException {
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(InputStream input=new DigestInputStream(stream.get(),md)) {
            check(input.transferTo(target)==size,"上传未完成，请重试");
        }
        return HexFormat.of().formatHex(md.digest());
    }
    public Row upload(Actor a,String filename,long size,Supplier<InputStream> stream) {
        allow(a.mayUpload());
        String name=required(filename,240,"文件名");
        check(name.chars().noneMatch(c->c<32 || c=='/' || c=='\\'),"请检查文件名");
        String ext=MediaInspector.extension(name);
        check(Set.of("pdf","png","jpg","jpeg","mp4","docx","xlsx","pptx").contains(ext),"支持 PDF、PNG、JPEG、MP4、DOCX、XLSX、PPTX");
        check(size>0 && size<=(ext.equals("mp4")?500:100)*MB,"文件为空或超过大小限制");
        Path temp=null;
        long job=0;
        try {
            String digest=copyDigest(stream,size,OutputStream.nullOutputStream());
            var input=List.of(name,digest);
            String hash=actions.inputHash(a,input);
            Reservation slot=Objects.requireNonNull(tx.execute(status->reserve(a,name,size,digest,hash)));
            if(slot.result()!=null)return slot.result();
            if(slot.owner())job=slot.id();
            temp=store.staging();
            try(OutputStream output=Files.newOutputStream(temp)){
                check(digest.equals(copyDigest(stream,size,output)),"文件在上传期间发生变化，请重新选择");
            }
            var type=MediaInspector.inspect(temp,ext);
            Path staged=temp;
            return actions.run(a,"file.upload",input,()->finish(a,slot.id(),staged,digest,size,type));
        } catch(IOException|NoSuchAlgorithmException|UncheckedIOException e) {
            release(a,job,"FAILED","文件存储不可用，请稍后重试");
            throw unavailable();
        } catch(RuntimeException error) {
            String hint=error instanceof Failure failure && failure.status==400
                ?failure.getMessage():"未能完成处理，请重新选择文件";
            release(a,job,"FAILED",hint);
            throw error;
        } finally {
            if(temp!=null) try { Files.deleteIfExists(temp); } catch(IOException ignored) { /* sweep handles stale files */ }
        }
    }
    private void release(Actor a,long id,String status,String hint) {
        if(id>0) db.update("UPDATE upload SET reserved=0,status=?,failure_hint=?,updated_at=? WHERE tenant_id=? AND id=? AND status='PROCESSING'",
                status,hint,db.now(),a.tenant(),id);
    }
    private Row finish(Actor a,long id,Path temp,String digest,long size,MediaInspector.Type type) {
        long t=a.tenant();
        lock(t);
        Row row=db.find("SELECT id FROM blob_object WHERE tenant_id=? AND sha256=?",t,digest);
        long blob;
        if(row==null) {
            Row stats=storage(t);
            long reserved=db.count("SELECT reserved FROM upload WHERE tenant_id=? AND id=?",t,id);
            check(stats.n("used")+stats.n("reserved")-reserved+size<=stats.n("capacity"),"存储空间不足");
            String key=UUID.randomUUID().toString();
            try { store.install(temp,key); } catch(IOException e) { throw unavailable(); }
            afterCommit(key,false);
            blob=db.insert("INSERT INTO blob_object(tenant_id,sha256,location,size,mime,previewable,created_at) VALUES(?,?,?,?,?,?,?)",
                t,digest,key,size,type.mime(),type.previewable(),db.now());
        } else blob=row.id();
        changed(db.update("UPDATE upload SET reserved=0,status='READY',blob_id=?,updated_at=? WHERE tenant_id=? AND id=? AND status='PROCESSING'",
            blob,db.now(),t,id));
        actions.log(a,"FILE",id,"上传文件","文件通过格式检查，等待绑定",null);
        Row ref=ref(t,id);
        boolean reuse=db.count("SELECT count(*) FROM upload WHERE tenant_id=? AND member_id=? AND blob_id=? AND id<>?",
                t,a.id(),blob,id)>0;
        boolean sameName=db.count("SELECT count(*) FROM upload WHERE tenant_id=? AND member_id=? AND name=? AND blob_id<>? AND status IN ('READY','BOUND')",
                t,a.id(),ref.s("name"),blob)>0;
        return ref.with("duplicate",reuse,"differentContent",sameName);
    }
    private void afterCommit(String key,boolean onCommit) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCompletion(int status) {
                if(status==(onCommit?STATUS_COMMITTED:STATUS_ROLLED_BACK)){
                    try { store.delete(key); } catch(IOException ignored) { /* retained for offline reconciliation */ }
                }
            }
        });
    }
    public Row discard(Actor a,long id) {
        lock(a.tenant());
        Row r=db.one("SELECT b.location,b.id FROM upload u JOIN blob_object b ON b.tenant_id=u.tenant_id AND b.id=u.blob_id WHERE u.tenant_id=? AND u.member_id=? AND u.id=? AND u.status='READY' FOR UPDATE",
            a.tenant(),a.id(),id);
        changed(db.update("UPDATE upload SET status='CANCELLED',blob_id=NULL,updated_at=? WHERE tenant_id=? AND id=? AND status='READY'",db.now(),a.tenant(),id));
        if(db.update("DELETE FROM blob_object WHERE tenant_id=? AND id=? AND NOT EXISTS(SELECT 1 FROM upload WHERE tenant_id=? AND blob_id=?)",
            a.tenant(),r.id(),a.tenant(),r.id())>0) afterCommit(r.s("location"),true);
        return actions.record(a,"FILE",id,"清理暂存","已解除未绑定文件引用");
    }
    public Row ref(long tenant,Long id) {
        if(id==null || id==0) return null;
        return db.one("SELECT "+FIELDS+FROM+" WHERE u.tenant_id=? AND u.id=? AND u.status IN ('READY','BOUND')",tenant,id);
    }
    public Row bind(Actor a,long id,boolean reading,boolean knownReference) {
        return bind(a,id,reading,knownReference,reading?"主阅读件":"工作源稿");
    }
    public Row bind(Actor a,long id,boolean reading,boolean knownReference,String purpose) {
        Row row=db.one("SELECT u.member_id,u.status FROM upload u WHERE u.tenant_id=? AND u.id=? FOR UPDATE",a.tenant(),id);
        allow(row.n("memberId")==a.id() || (knownReference && row.is("status","BOUND")));
        Row ref=ref(a.tenant(),id);
        if(reading) check(ref.yes("previewable"),"主阅读件需为可预览的 PDF、图片或 MP4");
        if(row.is("status","READY")) {
            changed(db.update("UPDATE upload SET status='BOUND',updated_at=? WHERE tenant_id=? AND id=? AND status='READY'",db.now(),a.tenant(),id));
            actions.log(a,"FILE",id,"绑定文件",purpose,null);
        }
        return ref;
    }
    public List<Row> attachments(long t,long rid) {
        return db.all("SELECT "+FIELDS+FROM+"""
             JOIN revision_attachment ra ON ra.tenant_id=u.tenant_id AND ra.upload_id=u.id
             WHERE ra.tenant_id=? AND ra.revision_id=? AND u.status='BOUND' ORDER BY ra.ordinal_no
             """,t,rid);
    }
    public void verifyWorkFiles(long t,long rid) {
        var refs=db.all("""
            SELECT r.source_id upload_id FROM revision r WHERE r.tenant_id=? AND r.id=? AND r.source_id IS NOT NULL
            UNION SELECT upload_id FROM revision_attachment WHERE tenant_id=? AND revision_id=?
            """,t,rid,t,rid);
        if(refs.isEmpty())return;
        var args=new ArrayList<Object>(List.of(t));
        refs.forEach(item->args.add(item.n("uploadId")));
        var files=db.all("SELECT b.location,b.sha256,b.size "+FROM+
            " WHERE u.tenant_id=? AND u.status='BOUND' AND u.id IN "+Db.marks(refs),args.toArray());
        if(files.size()!=refs.size()||!files.stream().allMatch(this::intact))
            throw conflict("FILE_UNAVAILABLE","工作源稿或附件不可用，请恢复文件或更换后重试");
    }
    public boolean available(long tenant,long id,String hash) {
        Row b=db.find("SELECT b.location,b.sha256,b.size "+FROM+" WHERE u.tenant_id=? AND u.id=? AND b.previewable=1 AND u.status='BOUND'",tenant,id);
        if (b==null || (hash!=null&&!hash.equals(b.s("sha256")))) return false;
        return intact(b);
    }
    private ObjectIntegrity.Verified verify(Row b) {
        return integrity.verify(store.locate(b.s("location")),b.n("size"),b.s("sha256"));
    }
    private boolean intact(Row b) {
        return verify(b)!=null;
    }
    public static final class Prepared {
        private final ObjectIntegrity.Verified object;
        private final ResponseEntity<Resource> response;
        private Prepared(ObjectIntegrity.Verified object,ResponseEntity<Resource> response) {
            this.object=object;
            this.response=response;
        }
        public ResponseEntity<Resource> response(){return response;}
        public long size(){return object.stamp().size();}
        public boolean accepts(String range) {
            if(range==null)return true;
            try {
                var ranges=HttpRange.parseRanges(range);
                if(ranges.isEmpty())return false;
                HttpRange.toResourceRegions(ranges,Objects.requireNonNull(response.getBody()));
                return true;
            } catch(IllegalArgumentException ex){return false;}
        }
    }
    public boolean current(Prepared prepared,long tenant,long id,String digest) {
        var checked=prepared.object;
        if(!checked.digest().equals(digest)||!integrity.unchanged(checked))return false;
        Row row=db.find("SELECT b.location,b.size,b.sha256 "+FROM+
            " WHERE u.tenant_id=? AND u.id=? AND b.previewable=1 AND u.status='BOUND'",tenant,id);
        return row!=null && checked.path().equals(store.locate(row.s("location"))) &&
            digest.equals(row.s("sha256")) && row.n("size")==prepared.size();
    }
    public ResponseEntity<Resource> stream(long tenant,long id,boolean download) {
        return prepare(tenant,id,download).response();
    }
    public Prepared prepare(long tenant,long id,boolean download) {
        Row row=db.one("SELECT "+FIELDS+",b.location "+FROM+" WHERE u.tenant_id=? AND u.id=? AND u.status IN ('READY','BOUND')",tenant,id);
        if(!download && !row.yes("previewable")) throw bad("该格式仅作源稿，请补充可预览阅读件");
        var verified=verify(row);
        if(verified==null)throw unavailable();
        Resource file=new FileSystemResource(verified.path());
        if(!file.isReadable()) throw unavailable();
        var disp=(download?ContentDisposition.attachment():ContentDisposition.inline()).filename(row.s("name"),StandardCharsets.UTF_8).build();
        return new Prepared(verified,ResponseEntity.ok().contentType(MediaType.parseMediaType(row.s("mime")))
            .header(HttpHeaders.CONTENT_DISPOSITION,disp.toString()).cacheControl(CacheControl.noStore()).body(file));
    }
    public ResponseEntity<byte[]> thumbnail(long tenant,long id) {
        Row row=db.one("SELECT b.location,b.size,b.sha256 "+FROM+
            " WHERE u.tenant_id=? AND u.id=? AND u.status='BOUND' AND b.mime IN ('image/png','image/jpeg')",tenant,id);
        if(!intact(row))throw unavailable();
        try {
            byte[] image=MediaInspector.thumbnail(store.locate(row.s("location")));
            return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore()).body(image);
        } catch(IOException ex) {throw unavailable();}
    }
    public void cleanup() {
        var cutoff=db.now().minus(Duration.ofHours(24));
        store.sweep(cutoff);
        db.update("UPDATE upload SET status='FAILED',reserved=0,failure_hint='处理超时，请重新选择文件' WHERE status='PROCESSING' AND updated_at<?",cutoff);
        for(Row r:db.all("SELECT id,tenant_id,member_id FROM upload WHERE status='READY' AND updated_at<? LIMIT 200",cutoff)){
            Actor a=new Actor(r.n("tenantId"),r.n("memberId"),"暂存清理",0,Set.of(),Map.of(),UUID.randomUUID().toString(),"");
            try { tx.executeWithoutResult(s->discard(a,r.id())); } catch(Failure ignore) { /* concurrently bound */ }
        }
    }
    private Failure unavailable(){return new Failure(503,"FILE_UNAVAILABLE","文件存储不可用，请稍后重试");}
}
