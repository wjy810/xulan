package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.storage.Vault;
import cn.xulan.asset.AssetAccess;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class ReleaseFiles {
    private final Db db;
    private final Vault vault;
    private final AssetAccess assets;
    public ReleaseFiles(Db db,Vault vault,AssetAccess assets){this.db=db;this.vault=vault;this.assets=assets;}
    public Row revision(long t,long rid) {
        Row r=db.one("""
            SELECT r.*,x.department_id,x.title,x.code,x.level,x.owner_id,x.status asset_status
            FROM revision r JOIN asset x ON x.tenant_id=r.tenant_id AND x.id=r.asset_id
            WHERE r.tenant_id=? AND r.id=?
            """,t,rid);
        return r;
    }
    public void verify(Row rev,Instant at,Rules rules) {
        check(rev.is("status","APPROVED") && rev.is("assetStatus","ACTIVE"),"请选择已通过技术审核的在管资料");
        check(rev.instant("startsAt")!=null && !at.isBefore(rev.instant("startsAt")),"计划时间早于源稿生效时间");
        Instant end=end(rev,rules);
        if(rev.instant("endsAt")!=null && rules.endsAt()!=null)
            check(!rules.endsAt().isAfter(rev.instant("endsAt")),"授权到期时间不能晚于源稿到期时间");
        check(end==null||end.isAfter(at),"授权到期时间需晚于生效时间");
        check(enough(at,end,rules),"剩余有效期不足完整签收期，请调整计划");
    }
    public boolean retired(long tenant,long revision,long device) {
        return db.count("SELECT count(*) FROM retired_scope WHERE tenant_id=? AND revision_id=? AND device_id=?",
            tenant,revision,device)!=0;
    }
    public static Instant end(Row rev,Rules rules){return rules.endsAt()==null?rev.instant("endsAt"):rules.endsAt();}
    public static boolean enough(Instant now,Instant end,Rules rules) {
        return end==null||now.isBefore(end)&&(!rules.required()||!now.plus(Duration.ofHours(rules.hours())).isAfter(end));
    }
    /** One approved binding per source revision and language. Pending translations never expose a file. */
    public Map<String,Row> bindings(long t,Row rev) {
        var result=new LinkedHashMap<String,Row>();
        result.put(rev.s("language"),binding(t,rev.id(),rev.s("language"),rev.n("readingId"),0,null,"APPROVED"));
        for(Row tr:db.all("SELECT id,language,reading_id,number,status FROM translation WHERE tenant_id=? AND revision_id=? ORDER BY id",t,rev.id())) {
            result.put(tr.s("language"),binding(t,rev.id(),tr.s("language"),tr.n("readingId"),tr.n("number"),tr.id(),tr.s("status")));
        }
        return result;
    }
    private Row binding(long t,long rid,String lang,long file,long number,Long task,String status) {
        Row value=Row.of("language",lang,"translationId",task,"translationStatus",status);
        if(!"APPROVED".equals(status)) return value;
        if(assets.disabled(t,rid,lang,file)||!vault.available(t,file,null)) return value.with("translationStatus","UNAVAILABLE");
        Row ref=vault.ref(t,file);
        return value.with("fileId",file,"fileName",ref.s("name"),"sha256",ref.s("sha256"),"translationNo",number);
    }
    public boolean valid(long t,Row d) {
        return valid(t,d,null);
    }
    public boolean valid(long t,Row d,Vault.Prepared checked) {
        if(d.n("fileId")==0||d.s("fileHash").isBlank()) return false;
        return db.count("""
            SELECT count(*) FROM revision r JOIN asset x ON x.tenant_id=r.tenant_id AND x.id=r.asset_id
            WHERE r.tenant_id=? AND r.id=? AND x.status='ACTIVE' AND r.status='APPROVED' AND r.starts_at<=?
              AND (r.ends_at IS NULL OR r.ends_at>?)
              AND ((r.language=? AND r.reading_id=? AND ?=0) OR EXISTS(
               SELECT 1 FROM translation tr WHERE tr.tenant_id=r.tenant_id AND tr.revision_id=r.id AND
                 tr.language=? AND tr.reading_id=? AND tr.number=? AND tr.status='APPROVED'))
            """,t,d.n("revisionId"),db.now(),db.now(),d.s("language"),d.n("fileId"),d.n("translationNo"),
            d.s("language"),d.n("fileId"),d.n("translationNo"))>0
            && !assets.disabled(t,d.n("revisionId"),d.s("language"),d.n("fileId"))
            && (checked==null?vault.available(t,d.n("fileId"),d.s("fileHash")):
                vault.current(checked,t,d.n("fileId"),d.s("fileHash")));
    }
}
