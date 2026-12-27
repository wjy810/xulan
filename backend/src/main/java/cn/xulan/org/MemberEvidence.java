package cn.xulan.org;

import cn.xulan.asset.AssetAccess;
import cn.xulan.core.*;
import cn.xulan.delivery.BatchAccess;
import cn.xulan.delivery.InboxQuery;
import cn.xulan.identity.Access;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.xulan.core.Failure.*;

/** A03-02 / A04-04. Read-only investigation. An administrator never impersonates the subject. */
@Service
@Transactional(readOnly=true)
public class MemberEvidence {
    public enum Action { WORK_READ, SOURCE_DOWNLOAD, EDIT, COMMENT, FORMAL_READ, FORMAL_DOWNLOAD }
    private final Db db;
    private final Access access;
    private final AssetAccess assets;
    private final InboxQuery inbox;
    private final BatchAccess batches;

    public MemberEvidence(Db db, Access access, AssetAccess assets, InboxQuery inbox, BatchAccess batches) {
        this.db=db;
        this.access=access;
        this.assets=assets;
        this.inbox=inbox;
        this.batches=batches;
    }

    private Row member(Actor operator,long id,boolean investigate) {
        if(investigate)operator.require("admin",0);
        operator.require("org");
        Row row=db.one("SELECT id,department_id,status,employed FROM member WHERE tenant_id=? AND id=?",
            operator.tenant(),id);
        operator.require("org",row.n("departmentId"));
        return row;
    }

    public Row history(Actor a,long id,int page,int size) {
        member(a,id,false);
        // Earlier events can refer to other departments. Only tenant-wide auditors see free text.
        String fields="e.id,e.action,e.created_at";
        if(a.can("audit",0) && a.can("org",0))fields+=",e.actor,e.detail,e.reason";
        return db.page(fields,"FROM audit_event e WHERE e.tenant_id=? AND e.object_type='MEMBER' AND e.object_id=?",
            "e.id DESC",List.of(a.tenant(),id),page,size);
    }

    public Row revisions(Actor a,long member,String q,int page,int size) {
        member(a,member,true);
        String filter=limited(q,80,"资产编号");
        String from="""
            FROM asset x JOIN revision r ON r.tenant_id=x.tenant_id AND r.asset_id=x.id
            WHERE x.tenant_id=?
            """;
        var args=new ArrayList<Object>(List.of(a.tenant()));
        if(!filter.isBlank()){from+=" AND x.code LIKE ?";args.add(Db.like(filter));}
        return db.page("r.id,x.code,r.number,r.status,r.language",from,"x.code,r.id DESC",args,page,size);
    }

    public Row explain(Actor a,long id,long revisionId,Action action) {
        Row target=member(a,id,true);
        Row rev=assets.revision(a.tenant(),revisionId,false);
        Row asset=assets.get(a,rev.n("assetId"),false);
        boolean active=target.yes("employed") && target.is("status","ACTIVE");
        var roles=roles(a.tenant(),id,asset.n("departmentId"),active);
        Row share=share(a.tenant(),id,asset);
        List<Row> formal=inbox.accessEvidence(a,id,revisionId);
        linkBatches(a,formal);
        Row summary=Row.of("active",active,"action",action,"code",asset.s("code"),"revisionId",revisionId,
            "roles",roles,"share",share,"formal",formal,"checkedAt",db.now());
        if(!active)return summary.with("allowed",false,"reason","账号未激活、已停用或成员已离职，所有入口均不可用");

        var user=access.actor(a.tenant(),id,a.request(),"");
        var work=assets.sources(user,asset,rev);
        var rights=work.rights();
        summary.with("owner",rights.owner(),"reviewer",work.reviewer(),"languageTask",work.languageTask());
        boolean enabled=asset.is("status","ACTIVE");
        boolean disabled=action==Action.WORK_READ && rev.get("readingId")!=null
            && assets.disabled(a.tenant(),rev.id(),rev.s("language"),rev.n("readingId"));
        boolean allowed=switch(action) {
            case WORK_READ -> work.read() && rev.get("readingId")!=null && !disabled;
            case SOURCE_DOWNLOAD -> rights.download() && rev.get("sourceId")!=null;
            case EDIT -> enabled && rights.edit() && rev.is("status","DRAFT");
            case COMMENT -> enabled && work.comment();
            case FORMAL_READ -> formal.stream().anyMatch(r->r.is("access","ACTIVE"));
            case FORMAL_DOWNLOAD -> formal.stream().anyMatch(r->r.is("access","ACTIVE") && r.yes("allowDownload"));
        };
        String reason=switch(action) {
            case WORK_READ -> allowed?"有工作阅读件查看权":disabled?"工作阅读件已停用":
                rev.get("readingId")==null?"这次修订没有工作阅读件":"没有适用的工作共享、责任人或指派任务";
            case SOURCE_DOWNLOAD -> allowed?"有源稿下载权":rev.get("sourceId")==null?"这次修订没有源稿":"没有责任人或明确授予的源稿下载权";
            case EDIT -> allowed?"可编辑这份草稿":!enabled?"资产已归档":!rev.is("status","DRAFT")?"这次修订已锁定":"没有草稿编辑权";
            case COMMENT -> allowed?"可添加普通批注":!enabled?"资产已归档":"没有批注授权或对应的待审核任务";
            case FORMAL_READ -> allowed?"可通过下列有效收件查看对应语种和设备的阅读件":"没有当前有效的正式收件";
            case FORMAL_DOWNLOAD -> allowed?"仅可下载下列允许下载的有效阅读件":"没有允许下载的有效正式收件";
        };
        return summary.with("allowed",allowed,"reason",reason);
    }

    private List<Row> roles(long tenant,long id,long department,boolean active) {
        var at=db.now();
        var grants=db.all("""
            SELECT r.id,r.code,r.name,r.permissions,g.scope_id,IF(g.scope_id=0,'全企业',d.name) scope,g.expires_at
            FROM role_grant g JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
            LEFT JOIN dictionary d ON d.tenant_id=g.tenant_id AND d.id=g.scope_id
            WHERE g.tenant_id=? AND g.member_id=? ORDER BY r.id,g.scope_id
            """,tenant,id);
        var tree=db.all("SELECT id,parent_id FROM dictionary WHERE tenant_id=? AND kind='departments' AND active=1",tenant);
        for(Row grant:grants) {
            long root=grant.n("scopeId");
            boolean covers=root==0 || !grant.is("code","ADMIN") && tree.stream().anyMatch(d->d.id()==root)
                && Access.descendants(Set.of(root),tree).contains(department);
            boolean expired=grant.instant("expiresAt")!=null&&!grant.instant("expiresAt").isAfter(at);
            grant.with("coversAsset",covers,"expired",expired,"effective",active&&covers&&!expired,
                "permissions",db.strings(grant.s("permissions")));
        }
        return grants;
    }

    private Row share(long t,long member,Row asset) {
        Row c=db.find("""
            SELECT can_comment,can_edit,can_download,expires_at,revoked_at FROM collaboration
            WHERE tenant_id=? AND asset_id=? AND member_id=?
            """,t,asset.id(),member);
        if(c==null)return null;
        String status=c.get("revokedAt")!=null?"REVOKED":!asset.is("status","ACTIVE")?"ARCHIVED":
            c.instant("expiresAt")!=null&&!c.instant("expiresAt").isAfter(db.now())?"EXPIRED":"ACTIVE";
        return c.with("status",status);
    }

    private void linkBatches(Actor a,List<Row> lines) {
        if(lines.isEmpty())return;
        var ids=lines.stream().map(r->r.n("batchId")).distinct().toList();
        var args=new ArrayList<Object>(List.of(a.tenant()));
        args.addAll(ids);
        String visible=batches.visible(a,args);
        var allowed=new HashSet<Long>();
        for(Row b:db.all("SELECT b.id "+BatchAccess.FROM+"WHERE b.tenant_id=? AND b.id IN "+Db.marks(ids)
            +" AND "+visible,args.toArray()))allowed.add(b.id());
        for(Row line:lines)line.put("canVisit",allowed.contains(line.n("batchId")));
    }
}
