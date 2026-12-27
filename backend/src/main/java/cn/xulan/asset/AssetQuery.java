package cn.xulan.asset;

import cn.xulan.core.*;
import cn.xulan.identity.AssignmentOptions;
import cn.xulan.storage.Vault;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class AssetQuery {
    private final Db db;
    private final AssetAccess access;
    private final Vault vault;
    private final Actions actions;
    private final AssignmentOptions assignments;

    public AssetQuery(Db db,AssetAccess access,Vault vault,Actions actions,AssignmentOptions assignments) {
        this.assignments=assignments;
        this.db=db;this.access=access;this.vault=vault;this.actions=actions;
    }

    public record Filters(String q,String type,Long deviceId,Long categoryId,String status,String tag,
                          Long ownerId,String language,boolean mine,Long folderId,Long departmentId,
                          String revisionStatus,Instant updatedFrom,Instant updatedTo,boolean thumbnails) {}
    private static final String FIELDS="""
       x.id,x.code,x.title,x.type,x.category_id,k.name category,x.owner_id,m.name owner,x.department_id,
       d.name department,x.level,x.tags,x.summary,x.status,x.version,x.updated_at,
       r.id matched_revision,r.number revision_no,r.status revision_status,
       (SELECT GROUP_CONCAT(v.name ORDER BY v.id SEPARATOR '||') FROM revision_device rd
        JOIN dictionary v ON v.tenant_id=rd.tenant_id AND v.id=rd.device_id
        WHERE rd.tenant_id=x.tenant_id AND rd.revision_id=r.id) devices
       """;
    private static final String META="""
       FROM asset x JOIN member m ON m.tenant_id=x.tenant_id AND x.owner_id=m.id
       JOIN dictionary d ON d.tenant_id=x.tenant_id AND x.department_id=d.id
       LEFT JOIN dictionary k ON k.tenant_id=x.tenant_id AND k.id=x.category_id
       """;

    private String assetMatches(String query,List<Object> args) {
        for(int i=0;i<3;i++)args.add(Db.like(query));
        return "(x.title LIKE ? OR x.code LIKE ? OR CAST(x.tags AS CHAR) LIKE ?)";
    }
    private String fileMatches(Actor a,String query,List<Object> args) {
        String name=Db.like(query);
        var match=new StringBuilder("(");
        match.append(access.visibleFileSql(a,args,false)).append("""
            AND EXISTS(SELECT 1 FROM upload u WHERE u.tenant_id=rv.tenant_id AND u.id=rv.reading_id AND u.name LIKE ?)
            """);
        args.add(name);
        match.append(" OR ").append(access.visibleFileSql(a,args,true)).append("""
            AND (EXISTS(SELECT 1 FROM upload u WHERE u.tenant_id=rv.tenant_id AND u.id=rv.source_id AND u.name LIKE ?)
              OR EXISTS(SELECT 1 FROM revision_attachment att JOIN upload u ON u.tenant_id=att.tenant_id AND u.id=att.upload_id
                  WHERE att.tenant_id=rv.tenant_id AND att.revision_id=rv.id AND u.name LIKE ?))
            """);
        args.add(name);args.add(name);
        if(a.has("author")) {
            match.append(" OR (x.owner_id=? ");args.add(a.id());
            AssetAccess.scope(a,"author",match,args);
            match.append("""
                AND EXISTS(SELECT 1 FROM translation tr JOIN upload u ON u.tenant_id=tr.tenant_id AND u.id=tr.reading_id
                   WHERE tr.tenant_id=rv.tenant_id AND tr.revision_id=rv.id AND tr.status<>'DISABLED' AND u.name LIKE ?))
                """);
            args.add(name);
        }
        return match.append(")").toString();
    }
    private String revisionJoin(Actor a,Filters f,List<Object> args) {
        var sql=new StringBuilder(" LEFT JOIN revision r ON r.tenant_id=x.tenant_id AND r.id=(SELECT rv.id FROM revision rv "+
            "WHERE rv.tenant_id=x.tenant_id AND rv.asset_id=x.id AND ");
        sql.append(access.visibleRevisionSql(a,args));
        // Select the best matching visible revision, not the last revision of the entire asset.
        if(f.language!=null&&!f.language.isBlank()) {
            sql.append(" AND (rv.language=? OR EXISTS(SELECT 1 FROM translation tr WHERE tr.tenant_id=rv.tenant_id AND tr.revision_id=rv.id AND tr.language=? AND tr.status='APPROVED'))");
            args.add(f.language);args.add(f.language);
        }
        if(f.q!=null&&!f.q.isBlank()) {
            sql.append(" AND (").append(assetMatches(f.q,args)).append(" OR ").append(fileMatches(a,f.q,args)).append(")");
        }
        if(f.deviceId!=null) {
            sql.append("""
                 AND EXISTS(SELECT 1 FROM revision_device rd WHERE rd.tenant_id=x.tenant_id AND rd.revision_id=rv.id AND rd.device_id=?)
                ORDER BY EXISTS(SELECT 1 FROM revision_scope rs WHERE rs.tenant_id=x.tenant_id AND rs.revision_id=rv.id AND rs.device_id=?) DESC,rv.id DESC LIMIT 1)
                """);
            args.add(f.deviceId);args.add(f.deviceId);
        } else sql.append(" ORDER BY rv.id DESC LIMIT 1) ");
        return sql.toString();
    }

    public Row list(Actor a,Filters f,int page,int size,boolean recent) {
        var args=new ArrayList<Object>();
        var sql=new StringBuilder(" FROM asset x ");
        if(recent) {
            sql.append(" JOIN recent_asset ra ON ra.tenant_id=x.tenant_id AND ra.asset_id=x.id AND ra.member_id=? ");
            args.add(a.id());
        }
        boolean search=f.q!=null&&!f.q.isBlank();
        boolean byStatus=f.revisionStatus!=null&&!f.revisionStatus.isBlank();
        boolean byLanguage=f.language!=null&&!f.language.isBlank();
        boolean needsRevision=byStatus || f.deviceId!=null || search || byLanguage;
        if(needsRevision) sql.append(revisionJoin(a,f,args));
        sql.append(" WHERE x.tenant_id=? AND x.status=? AND ");
        args.add(a.tenant());args.add("ARCHIVED".equals(f.status)?"ARCHIVED":"ACTIVE");
        sql.append(access.visibleSql(a,args));
        check(f.updatedFrom==null||f.updatedTo==null||f.updatedFrom.isBefore(f.updatedTo),"更新结束时间须晚于开始时间");
        if(f.updatedFrom!=null){sql.append(" AND x.updated_at>=?");args.add(f.updatedFrom);}
        if(f.updatedTo!=null){sql.append(" AND x.updated_at<?");args.add(f.updatedTo);}
        if(byStatus){
            check(Set.of("DRAFT","FROZEN","REVIEW","APPROVED","RETURNED","ARCHIVED","NONE").contains(f.revisionStatus),"请选择有效的修订状态");
            if(f.revisionStatus.equals("NONE"))sql.append(" AND r.id IS NULL");
            else {sql.append(" AND r.status=?");args.add(f.revisionStatus);}
        }
        if(f.deviceId!=null||byLanguage) sql.append(" AND r.id IS NOT NULL");
        if(f.mine) {sql.append(" AND x.owner_id=?");args.add(a.id());}
        if(f.folderId!=null) {
            sql.append(" AND EXISTS(SELECT 1 FROM folder_item fi WHERE fi.tenant_id=x.tenant_id AND fi.member_id=? AND fi.asset_id=x.id AND fi.folder_id=?)");
            args.add(a.id());args.add(f.folderId);
        }
        if(search)sql.append(" AND (r.id IS NOT NULL OR ").append(assetMatches(f.q,args)).append(")");
        if(f.type!=null && !f.type.isBlank()){sql.append(" AND x.type=?");args.add(f.type);}
        if(f.categoryId!=null){sql.append(" AND x.category_id=?");args.add(f.categoryId);}
        if(f.ownerId!=null){sql.append(" AND x.owner_id=?");args.add(f.ownerId);}
        if(f.departmentId!=null){sql.append(" AND x.department_id=?");args.add(f.departmentId);}
        if(f.tag!=null && !f.tag.isBlank()){sql.append(" AND JSON_CONTAINS(x.tags,JSON_QUOTE(?))");args.add(f.tag);}
        // Restrict the page in SQL before fetching display fields. A deep page should not resolve
        // every earlier revision, attachment or dictionary name just to count visible assets.
        int p=Math.max(1,Math.min(page,1000000)),s=Math.min(100,Math.max(size,1));
        long total=db.count("SELECT COUNT(*)"+sql,args.toArray());
        var result=Row.of("items",List.of(),"total",total,"page",p,"size",s);
        if((long)(p-1)*s>=total)return result;
        String sort=(recent?"ra.accessed_at":"x.updated_at")+" DESC,x.id DESC";
        String pick=" JOIN (SELECT x.tenant_id,x.id,"+(recent?"ra.accessed_at":"x.updated_at")+" sort_time"+
            (needsRevision?",r.id selected_revision":"")+sql+" ORDER BY "+sort+
            " LIMIT ? OFFSET ?) matched ON matched.tenant_id=x.tenant_id AND matched.id=x.id ";
        args.add(s);args.add((p-1)*s);
        String join=needsRevision?" LEFT JOIN revision r ON r.tenant_id=x.tenant_id AND r.id=matched.selected_revision ":revisionJoin(a,f,args);
        var rows=db.all("SELECT "+FIELDS+META+pick+join+" ORDER BY matched.sort_time DESC, x.id DESC",args.toArray());
        if(f.thumbnails)addThumbnails(a,rows);
        rows.forEach(item->normalize(a,item));
        return result.with("items",rows);
    }
    private void addThumbnails(Actor a,List<Row> items) {
        var ids=items.stream().map(v->v.nullable("matchedRevision")).filter(Objects::nonNull).toList();
        if(ids.isEmpty())return;
        var args=new ArrayList<Object>();
        args.add(a.tenant());
        args.addAll(ids);
        String visible=access.visibleRevisionSql(a,args,false);
        String sql="""
            SELECT rv.id FROM revision rv JOIN asset x ON x.tenant_id=rv.tenant_id AND x.id=rv.asset_id
            JOIN upload u ON u.tenant_id=rv.tenant_id AND u.id=rv.reading_id AND u.status='BOUND'
            JOIN blob_object b ON b.tenant_id=u.tenant_id AND b.id=u.blob_id AND b.mime IN ('image/jpeg','image/png')
            WHERE rv.tenant_id=? AND NOT EXISTS(SELECT 1 FROM disabled_file df WHERE df.tenant_id=rv.tenant_id
               AND df.revision_id=rv.id AND df.file_id=rv.reading_id AND df.language=rv.language)
            AND rv.id IN
            """+Db.marks(ids)+" AND "+visible;
        var allowed=new HashSet<Long>();
        for(Row r:db.all(sql,args.toArray()))allowed.add(r.id());
        for(Row item:items)if(allowed.contains(item.n("matchedRevision")))item.put("thumbnailRevisionId",item.n("matchedRevision"));
    }
    private void normalize(Actor a,Row row) {
        row.with("tags",db.strings(row.s("tags")),"devices",row.s("devices").isBlank()?List.of():List.of(row.s("devices").split("\\|\\|")),
           "canRestore",row.is("status","ARCHIVED") && row.n("ownerId")==a.id() && a.can("author",row.n("departmentId")),
           "canEdit",row.is("status","ACTIVE") && row.n("ownerId")==a.id() && a.can("author",row.n("departmentId")));
    }
    public Row detail(Actor a,long id) {
        Row asset=access.get(a,id,false);
        var rights=access.rights(a,asset);
        allow(rights.visible());
        long t=a.tenant();
        var revisions=new ArrayList<Row>();
        for(Row rev:db.all("SELECT id,asset_id,number,parent_id,status,archived_from,restored_from_id,language,general,change_note,starts_at,ends_at,version,source_id,reading_id,created_at FROM revision WHERE tenant_id=? AND asset_id=? ORDER BY id DESC",t,id)) {
            boolean review=rights.assigned() && access.assigned(a,rev);
            if(!rights.work() && !review && !(rights.distribute() && rev.is("status","APPROVED"))) continue;
            var dev=db.all("""
                SELECT d.id,d.name FROM revision_device rd JOIN dictionary d ON d.tenant_id=rd.tenant_id AND d.id=rd.device_id
                WHERE rd.tenant_id=? AND rd.revision_id=? ORDER BY d.id
                """,t,rev.id());
            var activeDevices=db.all("""
                SELECT s.device_id AS id,COALESCE(d.name,'通用资料') AS name FROM revision_scope s
                LEFT JOIN dictionary d ON d.tenant_id=s.tenant_id AND d.id=s.device_id
                WHERE s.tenant_id=? AND s.revision_id=? ORDER BY s.device_id
                """,t,rev.id());
            var retiredDevices=db.all("""
                SELECT s.device_id AS id,COALESCE(d.name,'通用资料') AS name FROM retired_scope s
                LEFT JOIN dictionary d ON d.tenant_id=s.tenant_id AND d.id=s.device_id
                WHERE s.tenant_id=? AND s.revision_id=? ORDER BY s.device_id
                """,t,rev.id());
            rev.with("canReview",review,"activeDevices",activeDevices,"retiredDevices",retiredDevices,
                "disabled",rev.n("readingId")!=0 && access.disabled(t,rev.id(),rev.s("language"),rev.n("readingId")),
                "deviceIds",dev.stream().map(Row::id).toList(),"devices",dev.stream().map(v->v.s("name")).toList(),
                "source",(rights.owner()||rights.download()||review)?vault.ref(t,rev.nullable("sourceId")):null,
                "attachments",rights.download()||review?vault.attachments(t,rev.id()):List.of(),
                "reading",rights.work()||review?vault.ref(t,rev.nullable("readingId")):null,
                "translations",rights.owner()||rights.distribute()?translationList(t,rev.id(),rights.owner()):List.of());
            rev.without("sourceId","readingId");
            revisions.add(rev);
        }
        Row out=db.one("SELECT "+FIELDS+META+" LEFT JOIN revision r ON r.tenant_id=x.tenant_id AND r.id=? WHERE x.tenant_id=? AND x.id=?",
            revisions.isEmpty()?0:revisions.getFirst().id(),t,id);
        normalize(a,out);
        boolean active=asset.is("status","ACTIVE");
        if(active&&rights.owner()) out.put("assignees",assignments.forAsset(a,asset.n("departmentId")));
        out.with("revisions",revisions,"canShare",active&&rights.owner(),"canSubmit",active&&rights.owner(),
            "canEdit",active&&rights.edit(),"canComment",active&&(rights.comment()||rights.assigned()),"canDistribute",rights.distribute(),
            "canDownload",rights.download(),"canManage",active&&rights.owner(),"canFile",rights.work());
        out.put("comments",rights.work()||rights.assigned()?db.all("""
            SELECT c.id,c.revision_id,c.body,c.required,c.resolved,c.location,c.parent_id,c.author_id,m.name author,c.created_at,c.resolved_at,u.name resolved_by
            FROM annotation c JOIN member m ON m.id=c.author_id AND m.tenant_id=c.tenant_id
            LEFT JOIN member u ON u.tenant_id=c.tenant_id AND u.id=c.resolved_by AND c.resolved=1
            WHERE c.tenant_id=? AND c.asset_id=? AND (? OR EXISTS(
              SELECT 1 FROM approval p WHERE p.tenant_id=c.tenant_id AND p.revision_id=c.revision_id
              AND p.type='SOURCE' AND p.status='PENDING' AND p.reviewer_id=?)) ORDER BY c.id DESC
            """,t,id,rights.work(),a.id()):List.of());
        out.put("shares",rights.owner()?db.all("""
            SELECT c.id,c.member_id,m.name,c.can_comment AS comment,c.can_edit AS edit,c.can_download AS download,c.expires_at
            FROM collaboration c JOIN member m ON m.id=c.member_id AND m.tenant_id=c.tenant_id
            WHERE c.tenant_id=? AND c.asset_id=? AND c.revoked_at IS NULL AND (c.expires_at IS NULL OR c.expires_at>?)
            """,t,id,db.now()):List.of());
        out.put("events",rights.owner()?actions.events(a,"ASSET",id):List.of());
        db.update("INSERT INTO recent_asset(tenant_id,member_id,asset_id,accessed_at) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE accessed_at=?",
            t,a.id(),id,db.now(),db.now());
        return out;
    }
    public static final String TR_FIELDS="""
        tr.id,r.asset_id,x.title,r.id revision_id,r.number revision_no,tr.language,tr.status,tr.version,tr.translator_id,
        u.name translator,tr.proofreader_id,p.name proofreader,tr.due_at,tr.note,tr.number,tr.reading_id,r.reading_id source_id
        """;
    public static final String TR_FROM="""
        FROM translation tr JOIN revision r ON r.tenant_id=tr.tenant_id AND r.id=tr.revision_id
        JOIN asset x ON x.tenant_id=tr.tenant_id AND x.id=r.asset_id
        JOIN member u ON u.tenant_id=tr.tenant_id AND u.id=tr.translator_id
        JOIN member p ON p.tenant_id=tr.tenant_id AND p.id=tr.proofreader_id
        """;
    public void files(long t,Row tr,boolean show) {
        tr.with("source",show?vault.ref(t,tr.nullable("sourceId")):null,"reading",show?vault.ref(t,tr.nullable("readingId")):null)
            .without("sourceId","readingId");
    }
    private List<Row> translationList(long t,long revision,boolean show) {
        var list=db.all("SELECT "+TR_FIELDS+TR_FROM+" WHERE tr.tenant_id=? AND tr.revision_id=? ORDER BY tr.id",t,revision);
        list.forEach(r->files(t,r,show));
        return list;
    }
}
