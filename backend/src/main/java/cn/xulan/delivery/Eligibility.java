package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Eligibility {
    private final Db db;
    private final Access access;
    private final Actions actions;
    public Eligibility(Db db,Access access,Actions actions) { this.db=db;this.access=access;this.actions=actions; }

    /** Explicit selection is an alternative to department selection, never to the policy boundary. */
    public record Audience(Set<Long> selected,Set<Long> permitted,Set<Long> managed,Set<Long> named) {
        public Audience(Set<Long> selected,Set<Long> permitted){this(selected,permitted,permitted,Set.of());}
        boolean manages(long department){return managed.contains(0L)||managed.contains(department);}
        boolean permits(long department) { return manages(department)&&(permitted.contains(0L)||permitted.contains(department)); }
        boolean permits(Row person) {
            long department=person.n("departmentId");
            return permits(department)||manages(department)&&named.contains(person.id());
        }
    }
    public Audience scope(long tenant,Rules r) {
        // A policy edit creates a new id. Resolve the exact revision frozen in this batch.
        Row policy=db.one("SELECT department_id,audience FROM policy WHERE tenant_id=? AND id=?",tenant,r.policyId());
        return scope(tenant,r,policy);
    }
    Audience scope(long tenant,Rules r,Row policy) {
        long root=policy.n("departmentId");
        var selected=access.departments(tenant,r.departmentIds(),r.includeChildren());
        var managed=root==0?Set.of(0L):access.departments(tenant,root,true);
        PolicyAudience limits=PolicyAudience.read(db,policy);
        if(limits==null)return new Audience(selected,managed);
        var permitted=access.departments(tenant,limits.roots(root),limits.includeChildren());
        return new Audience(selected,permitted,managed,Set.copyOf(limits.memberIds()));
    }
    public Row person(long t,long id) {
        return db.one("""
          SELECT m.*, (SELECT group_concat(s.device_id ORDER BY s.device_id) FROM service_device s
           WHERE s.tenant_id=m.tenant_id AND s.member_id=m.id) service_ids
          FROM member m WHERE m.tenant_id=? AND m.id=?
          """,t,id);
    }
    /** Local to a single read or recipient transaction. Never cache an approval across requests. */
    public java.util.function.BiPredicate<Long,Long> dispatchCheck(long tenant,long batch,Row revision) {
        var resolved=new HashMap<Long,Optional<Actor>>();
        return (approval,department)->resolved.computeIfAbsent(approval,aid->{
            Row decision=db.find("""
                SELECT p.applicant_id,COALESCE(p.snapshot->>'$.departmentId',original.snapshot->>'$.departmentId') approved_department,
                  COALESCE(p.snapshot->>'$.level',original.snapshot->>'$.level') approved_level
                FROM approval p JOIN distribution_batch b ON b.tenant_id=p.tenant_id AND b.id=p.target_id
                JOIN approval original ON original.tenant_id=b.tenant_id AND original.id=b.approval_id
                WHERE p.tenant_id=? AND p.id=? AND p.type IN ('BATCH','SUPPLEMENT') AND p.target_id=?
                  AND p.revision_id=? AND p.status='APPROVED' AND original.status='APPROVED'
                """,tenant,aid,batch,revision.id());
            if(decision==null||decision.n("approvedDepartment")!=revision.n("departmentId")||
                !decision.is("approvedLevel",revision.s("level")))return Optional.empty();
            try {
                Actor sender=access.actor(tenant,decision.n("applicantId"),"dispatch-check","");
                return sender.can("distribute",revision.n("departmentId"))?Optional.of(sender):Optional.empty();
            } catch(Failure unavailable){return Optional.empty();}
        }).filter(actor->actor.can("distribute",department)).isPresent();
    }
    public static Set<Long> devices(Row member) {
        var ids=new LinkedHashSet<Long>();
        if(!member.s("serviceIds").isBlank()) for(String s:member.s("serviceIds").split(",")) ids.add(Long.parseLong(s));
        return ids;
    }
    public static String reason(Row person,Rules r,Audience audience,long device) {
        if (!person.yes("employed")) return "已离职";
        if (!person.is("status","ACTIVE")) return "账号不可用";
        if (r.excludeIds().contains(person.id())) return "名单中明确排除";
        if (!audience.permits(person)) return "已离开策略允许的组织范围";
        if (!audience.selected().contains(person.n("departmentId")) && !r.memberIds().contains(person.id())) return "已离开获批的组织范围";
        if (person.n("jobId")==0||person.n("regionId")==0||!r.matches(person.n("jobId"),person.n("regionId"))) return "岗位或地区不再符合";
        if (device!=0 && !devices(person).contains(device)) return "不再服务指定设备";
        return "";
    }
    public boolean current(long t,Row delivery,Row person,Rules rules) {
        return person.s("language").equals(delivery.s("language"))
            && reason(person,rules,scope(t,rules),delivery.n("deviceId")).isEmpty();
    }

    /** Compare a proposed profile with each original obligation without changing the grant. */
    public Map<Long,List<Row>> impact(long t,Map<Long,Row> people) {
        if(people.isEmpty())return Map.of();
        var args=new ArrayList<Object>(List.of(t));
        args.addAll(people.keySet());
        var at=db.now();
        args.add(at);
        args.add(at);
        var affected=db.all("""
            SELECT d.id,d.member_id,d.batch_id,d.status,d.device_id,d.language,d.required,b.rules,p.department_id,p.audience,
                   g.status access_state,r.id receipt_id FROM delivery d
            JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id
            JOIN policy p ON p.tenant_id=b.tenant_id AND p.id=b.policy_id
            LEFT JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
            LEFT JOIN receipt r ON r.tenant_id=d.tenant_id AND r.delivery_id=d.id
            WHERE d.tenant_id=? AND d.member_id IN %s AND
              ((g.status='ACTIVE' AND g.starts_at<=? AND (g.ends_at IS NULL OR g.ends_at>?))
                OR d.status IN ('PENDING','HELD','FAILED'))
            ORDER BY d.batch_id,d.id
            """.formatted(Db.marks(people.keySet())),args.toArray());
        var scopes=new HashMap<Long,Audience>();
        var allRules=new HashMap<Long,Rules>();
        var result=new HashMap<Long,List<Row>>();
        for(Row d:affected) {
            Row person=people.get(d.n("memberId"));
            Rules rules=allRules.computeIfAbsent(d.n("batchId"),k->db.parse(d.s("rules"),Rules.class));
            var audience=scopes.computeIfAbsent(d.n("batchId"),k->scope(t,rules,d));
            String why=reason(person,rules,audience,d.n("deviceId"));
            if(why.isEmpty()&&!person.s("language").equals(d.s("language")))why="工作语言变更，需重新批准";
            d.without("rules","audience").with("reason",why);
            result.computeIfAbsent(person.id(),k->new ArrayList<>()).add(d);
        }
        return result;
    }
    // Called in the same transaction as the HR change. Losing a source never revives another one.
    @Transactional
    public void recheck(Actor actor,long memberId,String detail) {
        long t=actor.tenant();
        Row person=person(t,memberId);
        var cancelledBatches=new TreeSet<Long>();
        for(Row d:db.all("""
            SELECT d.*,b.rules FROM delivery d JOIN distribution_batch b ON b.tenant_id=d.tenant_id AND b.id=d.batch_id
            LEFT JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
            WHERE d.tenant_id=? AND d.member_id=? AND (g.status='ACTIVE' OR d.status IN ('PENDING','HELD','FAILED'))
            ORDER BY d.batch_id,d.id FOR UPDATE OF d,g
            """,t,memberId)) {
            Rules rules=db.parse(d.s("rules"),Rules.class);
            String why=reason(person,rules,scope(t,rules),d.n("deviceId"));
            boolean languageChanged=!person.s("language").equals(d.s("language"));
            if(why.isEmpty() && !languageChanged) continue;
            boolean reviewLanguage=why.isEmpty() && languageChanged;
            if(reviewLanguage) why="工作语言变更，需重新批准";
            if(d.is("status","DELIVERED")) {
                db.update("UPDATE access_grant SET status='REVOKED',ended_at=?,reason=? WHERE tenant_id=? AND delivery_id=? AND status='ACTIVE'",
                    db.now(),why,t,d.id());
            } else {
                db.update("UPDATE delivery SET status=?,reason=?,change_review=? WHERE tenant_id=? AND id=? AND status IN ('PENDING','HELD','FAILED')",
                    reviewLanguage?"FAILED":"CANCELLED",why,reviewLanguage,t,d.id());
                if(!reviewLanguage)cancelledBatches.add(d.n("batchId"));
            }
            actions.log(actor,"BATCH",d.n("batchId"),"人员变动复核","明细 "+d.id()+" · "+why,detail);
        }
        for(long batch:cancelledBatches) {
            db.update("""
                UPDATE distribution_batch b SET b.status='DELIVERED',b.updated_at=?
                WHERE b.tenant_id=? AND b.id=? AND b.status='PARTIAL' AND b.followup='OPEN'
                AND EXISTS(SELECT 1 FROM delivery d WHERE d.tenant_id=b.tenant_id AND d.batch_id=b.id AND d.status='DELIVERED')
                AND NOT EXISTS(SELECT 1 FROM delivery d WHERE d.tenant_id=b.tenant_id AND d.batch_id=b.id AND d.status NOT IN ('DELIVERED','CANCELLED'))
                """,db.now(),t,batch);
        }
    }
}
