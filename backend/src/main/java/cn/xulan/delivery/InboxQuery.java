package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.storage.Vault;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class InboxQuery {
    public record Filters(String q,String tab,Long deviceId,String language,Long categoryId) {}
    private static final String LINES="""
        SELECT i.id,i.member_id,i.batch_id,b.code batch_code,x.id asset_id,x.code,x.title,x.category_id,
          d.id delivery_id,d.device_id,COALESCE(v.name,'通用资料') device,i.language,r.id revision_id,r.number revision_no,
          d.translation_no,r.change_note,i.required,d.allow_download,i.delivered_at,i.due_at,i.opened_at,
          i.downloaded_at,rc.id receipt_id,rc.signed_at,i.file_id,d.file_hash,g.ends_at,g.reason access_reason,
          CASE WHEN g.status<>'ACTIVE' THEN g.status
           WHEN g.starts_at>? OR g.ends_at<=? OR r.ends_at<=? THEN 'EXPIRED'
           WHEN x.status<>'ACTIVE' OR r.status<>'APPROVED' OR z.file_id IS NOT NULL THEN 'REVOKED'
           WHEN rs.revision_id IS NULL OR rs.revision_id<>r.id THEN 'REPLACED'
           ELSE 'ACTIVE' END access
        FROM inbox_item i JOIN inbox_detail li ON li.tenant_id=i.tenant_id AND li.inbox_id=i.id
        JOIN delivery d ON d.tenant_id=i.tenant_id AND d.id=li.delivery_id AND d.member_id=i.member_id AND d.status='DELIVERED'
        JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id
        JOIN asset x ON x.tenant_id=d.tenant_id AND x.id=d.asset_id
        JOIN revision r ON r.tenant_id=d.tenant_id AND r.id=d.revision_id
        JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
        LEFT JOIN dictionary v ON v.tenant_id=d.tenant_id AND v.id=d.device_id
        LEFT JOIN revision_scope rs ON rs.tenant_id=d.tenant_id AND rs.asset_id=d.asset_id AND rs.device_id=d.device_id
        LEFT JOIN receipt rc ON rc.tenant_id=d.tenant_id AND rc.delivery_id=d.id
        LEFT JOIN disabled_file z ON z.tenant_id=d.tenant_id AND z.revision_id=d.revision_id AND z.language=d.language AND z.file_id=d.file_id
        WHERE i.tenant_id=? AND i.member_id=?
        """;
    private static final String SUMMARY="""
        SELECT id,MAX(batch_id) batch_id,MAX(batch_code) batch_code,MAX(asset_id) asset_id,MAX(code) code,MAX(title) title,
          COALESCE(GROUP_CONCAT(DISTINCT IF(access='ACTIVE',device,NULL) ORDER BY device SEPARATOR '、'),
                   GROUP_CONCAT(DISTINCT device ORDER BY device SEPARATOR '、')) device,
          MAX(language) language,MAX(revision_id) revision_id,MAX(revision_no) revision_no,MAX(translation_no) translation_no,
          MAX(change_note) change_note,MAX(required) required,MIN(IF(access='ACTIVE',allow_download,1)) allow_download,
          MAX(delivered_at) delivered_at,MAX(due_at) due_at,MAX(opened_at) opened_at,MAX(downloaded_at) downloaded_at,
          IF(SUM(access='ACTIVE' AND signed_at IS NULL)>0,NULL,MAX(signed_at)) signed_at,
          MAX(ends_at) ends_at,IF(SUM(access='ACTIVE')>0,'ACTIVE',MAX(access)) access,
          IF(SUM(access='ACTIVE')>0,NULL,MAX(access_reason)) access_reason
        FROM (
        """;
    private final Db db;
    private final Vault vault;
    private final ReleaseFiles releases;
    public InboxQuery(Db db,Vault vault,ReleaseFiles releases) {
        this.db=db;this.vault=vault;this.releases=releases;
    }
    private ArrayList<Object> args(Actor a) {
        var now=db.now();
        return new ArrayList<>(List.of(now,now,now,a.tenant(),a.id()));
    }
    private static String criteria(String alias,Filters filter,List<Object> args,boolean active) {
        String where="";
        if(filter.q!=null&&!filter.q.isBlank()) {
            where+=" AND (x.title LIKE ? OR x.code LIKE ? OR b.code LIKE ?)";
            for(int i=0;i<3;i++)args.add(Db.like(filter.q));
        }
        if(filter.language!=null&&!filter.language.isBlank()){where+=" AND "+alias+".language=?";args.add(filter.language);}
        if(filter.deviceId!=null){where+=" AND d.device_id=?";args.add(filter.deviceId);}
        if(filter.categoryId!=null){where+=" AND x.category_id=?";args.add(filter.categoryId);}
        return where;
    }
    public Db.Selection pending(Actor a) { return matching(a,new Filters("","pending",null,"",null)); }
    private Db.Selection matching(Actor a,Filters filter) {
        var args=args(a);
        String where="FROM ("+SUMMARY+LINES+criteria("i",filter,args,true)+") l GROUP BY id) item WHERE 1=1";
        where+=switch(Objects.toString(filter.tab,"all")) {
            case "active" -> " AND access='ACTIVE'";
            case "pending" -> " AND access='ACTIVE' AND required=1 AND signed_at IS NULL";
            case "signed" -> " AND signed_at IS NOT NULL";
            case "expired" -> " AND access<>'ACTIVE'";
            default -> "";
        };
        return new Db.Selection("*",where,args);
    }
    @SuppressWarnings("unchecked")
    public Row list(Actor a,Filters filter,int page,int size) {
        Row result=matching(a,filter).page(db,"(access='ACTIVE' AND required=1 AND signed_at IS NULL) DESC,IF(access='ACTIVE' AND required=1 AND signed_at IS NULL,due_at,NULL) ASC,id DESC",page,size);
        for(Row item:(List<Row>)result.get("items")) {
            item.with("required",item.yes("required"),"allowDownload",item.yes("allowDownload")&&item.is("access","ACTIVE"),"reading",null);
            if(!item.is("access","ACTIVE"))item.put("changeNote",null);
            if(item.n("translationNo")==0)item.put("translationNo",null);
        }
        return result.with("gaps","active".equals(filter.tab)?gaps(a,filter):List.of());
    }
    private List<Row> gaps(Actor a,Filters filters) {
        var args=new ArrayList<Object>(List.of(a.tenant(),a.id(),db.now(),db.now()));
        return db.all("""
            SELECT d.id,d.batch_id,x.code,x.title,COALESCE(v.name,'通用资料') device,d.language,r.number revision_no,
              m.name contact,d.reason FROM delivery d
            JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id
            JOIN member m ON m.tenant_id=b.tenant_id AND m.id=b.responsible_id
            JOIN asset x ON x.tenant_id=d.tenant_id AND x.id=d.asset_id
            JOIN revision r ON r.tenant_id=d.tenant_id AND r.id=d.revision_id
            JOIN revision_scope rs ON rs.tenant_id=d.tenant_id AND rs.revision_id=d.revision_id AND rs.device_id=d.device_id
            LEFT JOIN dictionary v ON v.tenant_id=d.tenant_id AND v.id=d.device_id
            WHERE d.tenant_id=? AND d.member_id=? AND d.status='HELD' AND b.activated_at IS NOT NULL
             AND b.followup='OPEN' AND (b.ends_at IS NULL OR b.ends_at>?) AND (r.ends_at IS NULL OR r.ends_at>?)
            """+criteria("d",filters,args,true)+" ORDER BY d.id DESC",args.toArray());
    }
    public record Entry(Row info,List<Row> lines,String scope) {}

    /** A04-04. Use the same receipt lines as stream/sign, without recording a view or exposing a file. */
    public List<Row> accessEvidence(Actor operator,long member,long revision) {
        operator.require("admin",0);
        var now=db.now();
        var checks=new HashMap<List<Object>,Boolean>();
        var result=new ArrayList<Row>();
        var blockedDownloads=new HashSet<Long>();
        for(Row line:db.all(LINES+" AND r.id=? ORDER BY i.id DESC,d.id",now,now,now,operator.tenant(),member,revision)) {
            if(line.is("access","ACTIVE")) {
                if(!line.yes("allowDownload"))blockedDownloads.add(line.id());
                var key=Arrays.asList(line.get("fileId"),line.get("fileHash"),line.get("language"),line.get("translationNo"));
                if(!checks.computeIfAbsent(key,k->releases.valid(operator.tenant(),line)))line.put("access","UNAVAILABLE");
            }
            result.add(line.only("id","batchId","batchCode","device","language","access","endsAt","allowDownload"));
        }
        for(Row item:result) {
            item.put("allowDownload",item.is("access","ACTIVE")&&!blockedDownloads.contains(item.id())&&item.yes("allowDownload"));
            item.remove("id");
        }
        return result;
    }
    /** Lock the inbox before testing grant state. Signing and revocation then have a serial order. */
    public Entry entry(Actor a,long id,boolean requireActive) {
        return entry(a,id,requireActive,null);
    }
    Entry entry(Actor a,long id,boolean requireActive,Vault.Prepared prepared) {
        Row item=db.one("SELECT * FROM inbox_item WHERE tenant_id=? AND id=? AND member_id=?"+(requireActive?" FOR UPDATE":""),a.tenant(),id,a.id());
        var args=args(a);args.add(id);
        if(requireActive) db.all("""
            SELECT g.delivery_id FROM inbox_detail di JOIN access_grant g ON g.tenant_id=di.tenant_id AND g.delivery_id=di.delivery_id
            WHERE di.tenant_id=? AND di.inbox_id=? ORDER BY g.delivery_id FOR UPDATE
            """,a.tenant(),id);
        List<Row> all=db.all(LINES+" AND i.id=? ORDER BY d.id",args.toArray());
        if(all.isEmpty())throw missing();
        var valid=all.stream().filter(line->line.is("access","ACTIVE")).toList();
        if(requireActive) {
            if(valid.isEmpty())throw conflict("GRANT_EXPIRED","该版本已失效，请返回我的资料查看当前版本");
            if(!releases.valid(a.tenant(),valid.getFirst(),prepared))throw conflict("FILE_UNAVAILABLE","该阅读件当前不可用，请联系资料负责人");
        }
        var relevant=valid.isEmpty()?all:valid;
        String devices=String.join("、",relevant.stream().map(line->line.s("device")).distinct().toList());
        String scope=Db.digest(db.json(valid.stream().map(r->r.n("deliveryId")).toList()));
        Row first=relevant.getFirst();
        item.putAll(first);
        item.with("device",devices,"allowDownload",!valid.isEmpty()&&valid.stream().allMatch(x->x.yes("allowDownload")),
            "access",valid.isEmpty()?first.s("access"):"ACTIVE","scope",scope,
            "signedAt",relevant.stream().allMatch(x->x.get("signedAt")!=null)?first.get("signedAt"):null,
            "translationNo",first.n("translationNo")==0?null:first.n("translationNo"),
            "scopeChanged",item.get("openedAt")!=null&&!item.is("openedScope",scope));
        return new Entry(item,valid,scope);
    }
    public Row detail(Actor a,long id) {
        var entry=entry(a,id,false);
        Row r=entry.info;
        boolean active=!entry.lines.isEmpty();
        if(r.get("signedAt")!=null) {
            Row receipt=db.one("""
                SELECT u.name,d.file_hash sha256 FROM receipt rc
                JOIN delivery d ON d.tenant_id=rc.tenant_id AND d.id=rc.delivery_id AND d.member_id=rc.member_id
                JOIN upload u ON u.tenant_id=rc.tenant_id AND u.id=rc.file_id
                WHERE rc.tenant_id=? AND rc.member_id=? AND rc.id=?
                """,a.tenant(),a.id(),r.n("receiptId"));
            r.put("receiptFile",receipt);
        }
        r.with("reading",active?vault.ref(a.tenant(),r.n("fileId")):null,"changeNote",active?r.get("changeNote"):null);
        r.put("issues",db.all("""
            SELECT i.id,i.type,i.status,i.created_at,i.resolution,i.resolved_at,i.due_at,
                   COALESCE(m.name,owner.name) assignee
            FROM issue i JOIN asset x ON x.tenant_id=i.tenant_id AND x.id=?
            JOIN member owner ON owner.tenant_id=x.tenant_id AND owner.id=x.owner_id
            LEFT JOIN member m ON m.tenant_id=i.tenant_id AND m.id=i.assignee_id
            WHERE i.tenant_id=? AND i.inbox_id=? AND i.member_id=? AND i.recall_id IS NULL ORDER BY i.id DESC
            """,r.n("assetId"),a.tenant(),id,a.id()));
        return r.without("tenantId","memberId","fileId","servedScope","openedScope","noticeId","fileHash","scope","deliveryId");
    }
}
