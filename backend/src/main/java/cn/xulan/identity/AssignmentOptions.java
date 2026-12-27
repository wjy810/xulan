package cn.xulan.identity;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.stereotype.Service;

/** Read-only assignment options. The command still resolves the actor and checks the current scope. */
@Service
public class AssignmentOptions {
    private final Db db;
    public AssignmentOptions(Db db) { this.db=db; }

    private record Candidate(Row person, Map<String,Set<Long>> grants) {
        boolean covers(String action,Collection<Long> departments) {
            Set<Long> scope=grants.getOrDefault(action,Set.of());
            return !scope.isEmpty() && (scope.contains(0L) || scope.containsAll(departments));
        }
        boolean covers(String action,long department) {
            Set<Long> scope=grants.getOrDefault(action,Set.of());
            return scope.contains(0L) || scope.contains(department);
        }
    }

    private Collection<Candidate> candidates(long tenant,Set<String> actions) {
        var roles=db.all("""
            SELECT m.id,m.employee_no,m.name,d.name department,g.scope_id,r.permissions
            FROM member m JOIN role_grant g ON g.tenant_id=m.tenant_id AND g.member_id=m.id
            JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
            JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
            WHERE m.tenant_id=? AND m.employed=1 AND m.status='ACTIVE'
            AND (g.expires_at IS NULL OR g.expires_at>?) AND JSON_OVERLAPS(r.permissions,CAST(? AS JSON))
            ORDER BY m.id,g.role_id,g.scope_id
            """,tenant,db.now(),db.json(actions));
        List<Row> tree=roles.stream().anyMatch(r->r.n("scopeId")!=0)
            ?db.all("SELECT id,parent_id FROM dictionary WHERE tenant_id=? AND kind='departments' AND active=1",tenant)
            :List.of();
        Map<Long,Set<Long>> scopes=new HashMap<>();
        scopes.put(0L,Set.of(0L));
        Map<Long,Candidate> result=new LinkedHashMap<>();
        for(Row role:roles) {
            var person=result.computeIfAbsent(role.id(),id->new Candidate(
                role.only("id","employeeNo","name","department"),new HashMap<>()));
            var scope=scopes.computeIfAbsent(role.n("scopeId"),root->Access.descendants(root,tree));
            for(String action:db.strings(role.s("permissions"))) {
                if(actions.contains(action)) person.grants().computeIfAbsent(action,key->new HashSet<>()).addAll(scope);
            }
        }
        return result.values();
    }

    public Row forAsset(Actor actor,long department) {
        var actions=Set.of("review","author","translate","proofread");
        var candidates=candidates(actor.tenant(),actions);
        Row result=new Row();
        for(String action:actions) {
            boolean excludeSelf=action.equals("review")||action.equals("author");
            result.put(action,candidates.stream().filter(p->!excludeSelf||p.person().id()!=actor.id())
                .filter(p->p.covers(action,department)).map(Candidate::person).toList());
        }
        return result;
    }

    public List<Row> reviewers(long tenant,String permission,long assetDepartment,List<Row> lines,Set<Long> excluded) {
        var departments=new HashSet<Long>();
        departments.add(assetDepartment);
        var members=new HashSet<Long>();
        for(Row row:lines) {
            departments.add(row.n("departmentId"));
            members.add(row.n("memberId"));
        }
        if(!members.isEmpty()) {
            var args=new ArrayList<Object>(List.of(tenant));
            args.addAll(members);
            var current=db.all("SELECT department_id FROM member WHERE tenant_id=? AND id IN "+Db.marks(members),args.toArray());
            if(current.size()!=members.size())return List.of();
            for(Row p:current)departments.add(p.n("departmentId"));
        }
        return candidates(tenant,Set.of(permission)).stream().filter(p->!excluded.contains(p.person().id()))
            .filter(p->p.covers(permission,departments)).map(Candidate::person).toList();
    }

    // A supplement may cover a subset of the original departments. Only expose the eligible
    // line IDs in this batch, never a reviewer's organization-wide list of permissions.
    public List<Row> supplements(Actor actor,long department,List<Row> lines) {
        var targets=lines.stream().filter(r->r.yes("canSupplement")).toList();
        if(targets.isEmpty())return List.of();
        var result=new ArrayList<Row>();
        for(var p:candidates(actor.tenant(),Set.of("approve"))) {
            if(p.person().id()==actor.id()||!p.covers("approve",department))continue;
            var ids=targets.stream().filter(r->p.covers("approve",r.n("departmentId"))
                && p.covers("approve",r.n("currentDepartmentId"))).map(Row::id).toList();
            if(ids.isEmpty())continue;
            result.add(p.person().with("rowIds",ids.size()==targets.size()?null:ids));
        }
        return result;
    }
}
