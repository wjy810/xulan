package cn.xulan.asset;

import static cn.xulan.core.Failure.*;
import cn.xulan.core.*;
import cn.xulan.identity.Access;
import cn.xulan.review.ApprovalAccess;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A07/A08. Explain changes using current grants, never the names of historical owners alone. */
@Service
public class AssetImpact {
    private final Db db;
    private final AssetAccess access;

    public AssetImpact(Db db,AssetAccess access){this.db=db;this.access=access;}

    @Transactional(readOnly=true)
    public Row workload(Actor a,long id) {
        var asset=access.get(a,id,false);
        access.requireOwner(a,asset);
        return workload(a.tenant(),id);
    }

    Row workload(long t,long id) {
        Row result=db.one("""
            SELECT
            (SELECT COUNT(*) FROM revision r WHERE r.tenant_id=x.tenant_id AND r.asset_id=x.id AND r.status='DRAFT') drafts,
            (SELECT COUNT(*) FROM approval ap WHERE ap.tenant_id=x.tenant_id AND ap.asset_id=x.id AND ap.status='PENDING') pending_approvals,
            (SELECT COUNT(*) FROM translation tr JOIN revision r ON r.id=tr.revision_id AND r.tenant_id=tr.tenant_id
              WHERE r.tenant_id=x.tenant_id AND r.asset_id=x.id AND tr.status IN ('OPEN','REVIEW','RETURNED')) open_translations,
            (SELECT COUNT(*) FROM distribution_batch b JOIN revision r ON r.id=b.revision_id AND r.tenant_id=b.tenant_id
              WHERE r.tenant_id=x.tenant_id AND r.asset_id=x.id AND b.followup='OPEN') open_batches,
            (SELECT COUNT(*) FROM issue i JOIN distribution_batch b ON b.tenant_id=i.tenant_id AND b.id=i.batch_id
              JOIN revision r ON r.id=b.revision_id AND r.tenant_id=b.tenant_id
              WHERE r.tenant_id=x.tenant_id AND r.asset_id=x.id AND i.status IN ('OPEN','PROCESSING')) open_issues,
            (SELECT COUNT(*) FROM collaboration c WHERE c.tenant_id=x.tenant_id AND c.asset_id=x.id AND c.revoked_at IS NULL
              AND (c.expires_at IS NULL OR c.expires_at>?)) active_shares,
            (SELECT COUNT(*) FROM delivery d JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
              WHERE d.tenant_id=x.tenant_id AND d.asset_id=x.id AND g.status='ACTIVE' AND (g.ends_at IS NULL OR g.ends_at>?)) active_deliveries
            FROM asset x WHERE x.tenant_id=? AND x.id=?
            """,db.now(),db.now(),t,id);
        var scopes=db.all("""
            SELECT s.revision_id,r.number,s.device_id,COALESCE(d.name,'通用') device
            FROM revision_scope s JOIN revision r ON r.tenant_id=s.tenant_id AND r.id=s.revision_id
            LEFT JOIN dictionary d ON d.tenant_id=s.tenant_id AND d.id=s.device_id
            WHERE s.tenant_id=? AND s.asset_id=? ORDER BY s.device_id
            """,t,id);
        List<String> blockers=new ArrayList<>();
        if(!scopes.isEmpty())blockers.add("尚有生效范围，请先办理退役");
        if(result.n("activeDeliveries")>0)blockers.add("仍有有效员工授权");
        if(result.n("pendingApprovals")>0)blockers.add("仍有待处理审批");
        if(result.n("openTranslations")>0)blockers.add("仍有未处理的翻译任务");
        if(result.n("openBatches")+result.n("openIssues")>0)blockers.add("仍有未结批次或异议");
        return result.with("activeScopes",scopes,"blockers",blockers,"canArchive",blockers.isEmpty());
    }

    static boolean sensitive(Row asset,long department,String level) {
        return department!=asset.n("departmentId")||"RESTRICTED".equals(level)&&!asset.is("level",level);
    }

    @Transactional(readOnly=true)
    public Row preview(Actor a,long id,AssetService.AssetInput input) {
        Row asset=access.get(a,id,false);
        access.requireOwner(a,asset);
        AssetAccess.editable(asset);
        long department=input.departmentId()==null?asset.n("departmentId"):input.departmentId();
        String level=input.level()==null?asset.s("level"):input.level();
        a.require("author",department);
        access.dictionary(a.tenant(),"departments",department);
        check(Set.of("RESTRICTED","INTERNAL").contains(level),"请选择密级");
        if(input.version()==null||input.version()!=asset.n("version"))throw stale();
        return measure(a,asset,department,level);
    }

    Row measure(Actor a,Row asset,long department,String level) {
        long t=a.tenant(),id=asset.id();
        boolean reset=sensitive(asset,department,level);
        Row target=db.one("SELECT id,name FROM dictionary WHERE tenant_id=? AND id=? AND kind='departments'",t,department);
        Row origin=db.one("SELECT id,name FROM dictionary WHERE tenant_id=? AND id=? AND kind='departments'",t,asset.n("departmentId"));
        List<Row> shares=reset?db.all("""
            SELECT c.id,c.member_id,c.can_edit,c.can_comment,c.can_download,c.expires_at,m.name,m.department_id
            FROM collaboration c JOIN member m ON m.tenant_id=c.tenant_id AND m.id=c.member_id
            WHERE c.tenant_id=? AND c.asset_id=? AND c.revoked_at IS NULL AND (c.expires_at IS NULL OR c.expires_at>?)
            ORDER BY c.id
            """,t,id,db.now()):List.of();
        var roles=new HashMap<Long,Set<String>>();
        for(Row grant:db.all(Access.ROLE_SCOPE_CTE+"""
            SELECT DISTINCT g.member_id,rl.id,CAST(rl.permissions AS CHAR) permissions
            FROM grants_by_dept g JOIN app_role rl ON rl.tenant_id=? AND rl.id=g.role_id
            WHERE g.scope_id IN (0,?) ORDER BY g.member_id,rl.id
            """,t,db.now(),t,t,department))
            roles.computeIfAbsent(grant.n("memberId"),k->new HashSet<>()).addAll(db.strings(grant.s("permissions")));
        var approvals=db.all("""
            SELECT p.id,p.type,p.reviewer_id,p.round FROM approval p
            WHERE p.tenant_id=? AND p.asset_id=? AND p.status='PENDING' ORDER BY p.id
            """,t,id);
        var reroute=approvals.stream().filter(r->!roles.getOrDefault(r.n("reviewerId"),Set.of())
            .contains(ApprovalAccess.permission(r.s("type")))).toList();
        var tasks=db.all("""
            SELECT tr.id,tr.language,tr.translator_id,tr.proofreader_id,tr.status,tr.version
            FROM translation tr JOIN revision r ON r.tenant_id=tr.tenant_id AND r.id=tr.revision_id
            WHERE r.tenant_id=? AND r.asset_id=? AND tr.status IN ('OPEN','RETURNED','REVIEW') ORDER BY tr.id
            """,t,id);
        var handover=tasks.stream().filter(r->!r.is("status","REVIEW")&&
            (!roles.getOrDefault(r.n("translatorId"),Set.of()).contains("translate")||
             !roles.getOrDefault(r.n("proofreaderId"),Set.of()).contains("proofread"))).toList();
        Row counts=workload(t,id);
        String hash=Db.digest(db.json(List.of(t,a.id(),id,asset.n("version"),origin,target,asset.s("level"),level,
            shares,approvals,tasks,reroute,handover,counts)));
        var visible=shares.stream().map(r->a.can("author",r.n("departmentId"))?r:Row.of("name","范围外协作者")).toList();
        return counts.with("fromDepartment",origin,"toDepartment",target,"fromLevel",asset.s("level"),"toLevel",level,
            "revokedShares",visible,"reassignApprovals",reroute.stream().map(r->r.only("id","type")).toList(),
            "reassignTranslations",handover.stream().map(r->r.only("id","language")).toList(),"impactHash",hash);
    }
}
