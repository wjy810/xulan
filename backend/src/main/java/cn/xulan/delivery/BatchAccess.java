package cn.xulan.delivery;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class BatchAccess {
    private static final String LABELS="""
        r.asset_id,r.number revision_no,x.code asset_code,x.title asset_title,x.owner_id,x.department_id,
        m.name creator,p.name policy_name,p.version policy_version,c.name responsible
        """;
    public static final String FIELDS="b.*,"+LABELS;
    public static final String SUMMARY="""
        b.id,b.code,b.title,b.policy_id,b.revision_id,b.rules,b.creator_id,b.responsible_id,b.starts_at,b.ends_at,
        b.status,b.followup,b.version,b.preview_id,b.approval_id,b.related_id,b.created_at,b.updated_at,
        b.activated_at,b.closed_at,b.close_reason,
        """+LABELS;
    public static final String FROM="""
        FROM distribution_batch b JOIN revision r ON r.tenant_id=b.tenant_id AND r.id=b.revision_id
        JOIN asset x ON x.tenant_id=b.tenant_id AND x.id=r.asset_id
        JOIN member m ON m.tenant_id=b.tenant_id AND m.id=b.creator_id
        JOIN member c ON c.tenant_id=b.tenant_id AND c.id=b.responsible_id
        JOIN policy p ON p.tenant_id=b.tenant_id AND p.id=b.policy_id
        """;
    private final Db db;
    public BatchAccess(Db db){this.db=db;}
    /** Match both departments under a single action. The columns are fixed SQL aliases. */
    public static String visibleLine(Actor a,List<Object> args,String original,String current) {
        if(a.can("track",0)||a.can("distribute",0))return "TRUE";
        var clauses=new ArrayList<String>();
        for(String action:List.of("track","distribute")) {
            var scope=a.scope(action);
            if(scope.isEmpty())continue;
            clauses.add("("+original+" IN "+Db.marks(scope)+" AND "+current+" IN "+Db.marks(scope)+")");
            args.addAll(scope);args.addAll(scope);
        }
        return clauses.isEmpty()?"FALSE":"("+String.join(" OR ",clauses)+")";
    }
    public static boolean tracksRecipient(Db db,Actor a,long batch,long member,long current) {
        if(!a.can("track",current))return false;
        if(a.can("track",0))return true;
        Row bm=db.find("SELECT department_id FROM batch_member WHERE tenant_id=? AND batch_id=? AND member_id=?",
            a.tenant(),batch,member);
        return bm!=null&&a.can("track",bm.n("departmentId"));
    }
    static String trackLine(Actor a,List<Object> args,String original,String current) {
        if(a.can("track",0))return "TRUE";
        var scope=a.scope("track");
        if(scope.isEmpty())return "FALSE";
        args.addAll(scope);args.addAll(scope);
        return "("+original+" IN "+Db.marks(scope)+" AND "+current+" IN "+Db.marks(scope)+")";
    }
    public String visible(Actor a,List<Object> args) {
        var sql=new StringBuilder(" (false");
        for(String perm:List.of("track","distribute")) {
            var scope=a.scope(perm);
            if(scope.contains(0L)) return " (true) ";
        }
        var track=a.scope("track");
        if(!track.isEmpty()) {
            sql.append(" OR EXISTS(SELECT 1 FROM batch_member bm JOIN member u ON u.tenant_id=bm.tenant_id AND u.id=bm.member_id")
               .append(" WHERE bm.tenant_id=b.tenant_id AND bm.batch_id=b.id AND bm.department_id IN ").append(Db.marks(track))
               .append(" AND u.department_id IN ").append(Db.marks(track)).append(")");
            args.addAll(track);args.addAll(track);
        }
        var dist=a.scope("distribute");
        if(!dist.isEmpty()) {
            sql.append(" OR (b.creator_id=? AND x.department_id IN ").append(Db.marks(dist)).append(")");
            args.add(a.id());args.addAll(dist);
        }
        return sql.append(")").toString();
    }
    public Row get(long t,long id,boolean lock) {
        if(lock) db.one("SELECT id FROM distribution_batch WHERE tenant_id=? AND id=? FOR UPDATE",t,id);
        return db.one("SELECT "+FIELDS+FROM+" WHERE b.tenant_id=? AND b.id=?",t,id);
    }
    public Row visibleBatch(Actor a,long id) {
        return visibleBatch(a,id,true);
    }
    Row visibleBatch(Actor a,long id,boolean evidence) {
        var args=new ArrayList<Object>(List.of(a.tenant(),id));
        String sql="SELECT "+(evidence?FIELDS:SUMMARY)+FROM+" WHERE b.tenant_id=? AND b.id=? AND "+visible(a,args);
        return db.one(sql,args.toArray());
    }
    public boolean all(Actor a,String permission,long id) {
        var scope=a.scope(permission);
        if(scope.contains(0L)) return true;
        if(scope.isEmpty()) return false;
        var args=new ArrayList<Object>(List.of(a.tenant(),id));args.addAll(scope);args.addAll(scope);
        return db.count("""
            SELECT count(*) FROM batch_member bm JOIN member m ON m.tenant_id=bm.tenant_id AND m.id=bm.member_id
            WHERE bm.tenant_id=? AND bm.batch_id=? AND (bm.department_id NOT IN
            """+Db.marks(scope)+" OR m.department_id NOT IN "+Db.marks(scope)+")",args.toArray())==0;
    }
    public boolean manages(Actor a,Row batch) {
        return a.can("distribute",batch.n("departmentId")) && all(a,"distribute",batch.id());
    }
    public Row manage(Actor a,long id) {
        Row b=get(a.tenant(),id,true);
        allow(manages(a,b));
        return b;
    }
    public Rules rules(Row batch){return db.parse(batch.s("rules"),Rules.class);}
    public static List<Long> scopes(Rules rules){return rules.deviceIds().isEmpty()?List.of(0L):rules.deviceIds();}
    public static String path(long id){return "/distribution/batches/"+id;}
    public static void ongoing(Row b) {
        check(b.is("followup","OPEN") && b.is("status","PARTIAL","DELIVERED","RUNNING"),"批次当前状态不允许该操作");
    }
    public static boolean tracking(Row b) {
        return b.is("followup","OPEN")&&b.is("status","PARTIAL","DELIVERED","RUNNING","STOPPED");
    }
}
