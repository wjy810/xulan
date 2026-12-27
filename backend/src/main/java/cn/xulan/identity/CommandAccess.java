package cn.xulan.identity;

import static cn.xulan.core.Failure.*;

import cn.xulan.asset.AssetAccess;
import cn.xulan.core.*;
import cn.xulan.delivery.BatchAccess;
import cn.xulan.delivery.Lifecycle;
import cn.xulan.delivery.PolicyAudience;
import cn.xulan.review.ApprovalAccess;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * A command id proves that the same actor submitted something. It does not confer
 * ongoing access. Check the current object before serving either kind of retry.
 */
@Component
public final class CommandAccess implements Actions.ResultAuthority {
    private final Db db;
    private final AssetAccess assets;
    private final BatchAccess batches;
    private final ApprovalAccess approvals;

    public CommandAccess(Db db,AssetAccess assets,BatchAccess batches,ApprovalAccess approvals) {
        this.db=db;
        this.assets=assets;
        this.batches=batches;
        this.approvals=approvals;
    }

    @Override
    public void require(Actor a,String op,Row result,List<Long> subjects) {
        // These operations only acknowledge personal records. Lookup is already bound to
        // the authenticated tenant and actor. In particular a receipt survives recall.
        if(op.equals("profile")||op.startsWith("message.read.")||op.startsWith("folder.")||
           op.startsWith("inbox.sign.")||op.startsWith("inbox.issue."))return;
        if(op.equals("settings")||op.startsWith("role:")||op.startsWith("member_roles:")) {
            a.require("admin",0);
        } else if(op.startsWith("member:")||op.startsWith("member_handover:")||op.startsWith("member_status:")) {
            a.require("org",db.one("SELECT department_id FROM member WHERE tenant_id=? AND id=?",a.tenant(),result.id()).n("departmentId"));
        } else if(op.startsWith("dict:")) {
            if(op.startsWith("dict:departments:"))a.require("org",result.id());
            else allow(a.can("org",0)||op.startsWith("dict:categories:")&&a.can("author",0));
        } else if(op.startsWith("import_commit:")) {
            requireImport(a,result.id());
        } else if(op.equals("file.upload")) {
            allow(a.mayUpload()&&db.count("""
                SELECT COUNT(*) FROM upload WHERE tenant_id=? AND member_id=? AND id=? AND status IN ('READY','BOUND')
                """,a.tenant(),a.id(),result.id())==1);
        } else if(op.startsWith("discard.")) {
            allow(a.mayUpload());
        } else if(op.startsWith("inbox.open.")) {
            allow(db.count("""
                SELECT COUNT(*) FROM inbox_detail s JOIN inbox_item i ON i.tenant_id=s.tenant_id AND i.id=s.inbox_id
                JOIN access_grant g ON g.tenant_id=s.tenant_id AND g.delivery_id=s.delivery_id
                WHERE i.tenant_id=? AND i.id=? AND i.member_id=? AND g.status='ACTIVE' AND g.starts_at<=?
                  AND (g.ends_at IS NULL OR g.ends_at>?)
                """,a.tenant(),result.id(),a.id(),db.now(),db.now())>0);
        } else if(op.startsWith("batch.")) {
            requireBatch(a,op,result,subjects);
        } else if(op.startsWith("policy.")) {
            var args=new ArrayList<Object>(List.of(a.tenant(),result.id()));
            allow(db.count("SELECT COUNT(*) FROM policy p WHERE p.tenant_id=? AND p.id=? AND "+
                PolicyAudience.visible(a,args),args.toArray())==1);
        } else if(op.startsWith("approval.decision.")) {
            Row p=db.one("SELECT * FROM approval WHERE tenant_id=? AND id=?",a.tenant(),result.id());
            // A successful admin reassignment acknowledges only the id and PENDING state.
            if(!(result.is("status","PENDING")&&a.can("admin",0)))
                approvals.requireParticipant(a,p,db.parse(p.s("snapshot"),Row.class));
        } else if(op.startsWith("issue.")||op.startsWith("member_change.resolve.")) {
            requireResolution(a,op.startsWith("issue."),result.id());
        } else if(op.startsWith("recall.retry.")) {
            String[] parts=op.split("\\.");
            Lifecycle.requireLine(db,a,Long.parseLong(parts[2]),Long.parseLong(parts[3]));
        } else {
            requireWork(a,op,result);
        }
    }

    private void requireImport(Actor a,long id) {
        a.require("org");
        if(a.can("org",0))return;
        var scope=a.scope("org");
        var args=new ArrayList<Object>(List.of(a.tenant(),a.id(),id));
        args.addAll(scope);args.addAll(scope);
        allow(db.count("""
            SELECT COUNT(*) FROM import_job j
            WHERE j.tenant_id=? AND j.member_id=? AND j.id=? AND NOT EXISTS (
              SELECT 1 FROM JSON_TABLE(j.rows_json,'$[*]' COLUMNS(
                employee_no VARCHAR(50) PATH '$.employeeNo',department_id BIGINT PATH '$.departmentId')) r
              LEFT JOIN member m ON m.tenant_id=j.tenant_id AND m.employee_no=r.employee_no
              WHERE m.id IS NULL OR r.department_id IS NULL OR m.department_id NOT IN %s OR r.department_id NOT IN %s)
            """.formatted(Db.marks(scope),Db.marks(scope)),args.toArray())==1);
    }

    private void requireResolution(Actor a,boolean issue,long id) {
        Row c=db.one("SELECT m.department_id,c.member_id"+(issue?",c.batch_id":"")+" FROM "+(issue?"issue":"member_change")+
            " c JOIN member m ON m.tenant_id=c.tenant_id AND m.id=c.member_id WHERE c.tenant_id=? AND c.id=?",a.tenant(),id);
        if(issue?BatchAccess.tracksRecipient(db,a,c.n("batchId"),c.n("memberId"),c.n("departmentId")):a.can("track",c.n("departmentId")))return;
        if(issue)assets.requireOwner(a,batches.get(a.tenant(),c.n("batchId"),false));
        else a.require("org",c.n("departmentId"));
    }

    private static long target(String operation) {
        return Long.parseLong(operation.substring(operation.lastIndexOf('.')+1));
    }

    private void requireBatch(Actor a,String op,Row result,List<Long> subjects) {
        long id=op.startsWith("batch.save.")?result.id():target(op);
        if(op.startsWith("batch.export.")) {
            allow(a.has("track")||a.has("distribute"));
            // The ticket contains no rows. Download and description revalidate the exact selection.
            var args=new ArrayList<Object>(List.of(a.tenant(),id));
            allow(db.count("SELECT COUNT(*) "+BatchAccess.FROM+" WHERE b.tenant_id=? AND b.id=? AND "+
                batches.visible(a,args),args.toArray())==1);
            return;
        }
        if(op.startsWith("batch.remind.")) {
            a.require("track");
            if(subjects.isEmpty())allow(batches.all(a,"track",id));
            else if(!a.can("track",0)) {
                var scope=a.scope("track");
                var args=new ArrayList<Object>(List.of(a.tenant(),id));
                args.addAll(subjects);args.addAll(scope);args.addAll(scope);
                allow(db.count("""
                    SELECT COUNT(*) FROM delivery d
                    JOIN batch_member bm ON bm.tenant_id=d.tenant_id AND bm.batch_id=d.batch_id AND bm.member_id=d.member_id
                    JOIN member m ON m.tenant_id=d.tenant_id AND m.id=d.member_id
                    WHERE d.tenant_id=? AND d.batch_id=? AND d.id IN %s AND bm.department_id IN %s AND m.department_id IN %s
                    """.formatted(Db.marks(subjects),Db.marks(scope),Db.marks(scope)),args.toArray())==subjects.size());
            }
            return;
        }
        Row b=batches.get(a.tenant(),id,false);
        if(op.startsWith("batch.recall.")) {
            Row r=db.one("SELECT type FROM recall WHERE tenant_id=? AND batch_id=? AND actor_id=? AND id=?",
                a.tenant(),id,a.id(),result.id());
            if(r.is("type","BAD_FILE")) {
                assets.requireOwner(a,b);
                return;
            }
        }
        allow(batches.manages(a,b));
        if(op.startsWith("batch.preview.")&&!a.can("distribute",0)) {
            // The draft could have been edited, replacing batch_member since this preview.
            Row p=db.one("SELECT rows_json FROM impact_preview WHERE tenant_id=? AND id=? AND batch_id=?",
                a.tenant(),result.n("previewId"),id);
            approvals.requireScope(a,"distribute",Row.of("rows",db.rows(p.s("rowsJson"))));
        }
    }

    private void requireWork(Actor a,String op,Row result) {
        if(op.equals("assets.organize")) {
            a.require("author");
            var ids=db.rows(db.json(result.get("items"))).stream().filter(r->!r.is("result","SKIP")).map(Row::id).distinct().toList();
            if(ids.isEmpty())return;
            var args=new ArrayList<Object>(List.of(a.tenant(),a.id()));args.addAll(ids);
            var filter=new StringBuilder("SELECT COUNT(*) FROM asset x WHERE x.tenant_id=? AND x.owner_id=? AND x.id IN "+Db.marks(ids));
            AssetAccess.scope(a,"author",filter,args);
            allow(db.count(filter.toString(),args.toArray())==ids.size());
        } else if(op.startsWith("asset.")) {
            assets.requireOwner(a,assets.get(a,result.id(),false));
        } else if(op.startsWith("share.")) {
            Row c=db.one("""
                SELECT c.asset_id,m.department_id FROM collaboration c JOIN member m
                  ON m.tenant_id=c.tenant_id AND m.id=c.member_id WHERE c.tenant_id=? AND c.id=?
                """,a.tenant(),result.id());
            assets.requireOwner(a,assets.get(a,c.n("assetId"),false));
            if(!op.startsWith("share.revoke."))a.require("author",c.n("departmentId"));
        } else if(op.startsWith("comment.")) {
            Row c=db.one("SELECT asset_id,revision_id FROM annotation WHERE tenant_id=? AND id=?",a.tenant(),result.id());
            var rights=assets.rights(a,assets.get(a,c.n("assetId"),false));
            allow(rights.comment()||rights.assigned()&&assets.assigned(a,assets.revision(a.tenant(),c.n("revisionId"),false)));
        } else if(op.startsWith("file.disable.")) {
            assets.requireOwner(a,assets.get(a,Long.parseLong(op.split("\\.")[3]),false));
        } else if(op.startsWith("revision.create.")||op.startsWith("revision.save.")) {
            allow(assets.rights(a,assetOf(a,result.id())).edit());
        } else if(op.startsWith("revision.freeze.")||op.startsWith("revision.retire.")||
                  op.startsWith("source.submit.")||op.startsWith("translation.assign.")) {
            assets.requireOwner(a,assetOf(a,target(op)));
        } else if(op.startsWith("translation.")) {
            Row task=db.one("SELECT revision_id,translator_id FROM translation WHERE tenant_id=? AND id=?",a.tenant(),target(op));
            Row x=assetOf(a,task.n("revisionId"));
            if(op.startsWith("translation.reassign."))assets.requireOwner(a,x);
            else allow(task.n("translatorId")==a.id()&&a.can("translate",x.n("departmentId")));
        } else throw forbidden();
    }

    private Row assetOf(Actor a,long revision) {
        return db.one("""
            SELECT x.id,x.owner_id,x.department_id,x.status FROM revision r
            JOIN asset x ON x.tenant_id=r.tenant_id AND x.id=r.asset_id WHERE r.tenant_id=? AND r.id=?
            """,a.tenant(),revision);
    }
}
