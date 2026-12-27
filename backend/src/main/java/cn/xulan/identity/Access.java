package cn.xulan.identity;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class Access {
    /** Effective role scopes for a single tenant. Bind tenant, instant, tenant. */
    public static final String ROLE_SCOPE_CTE="""
        WITH RECURSIVE grants_by_dept AS (
          SELECT g.member_id,g.scope_id,rl.id role_id FROM role_grant g
          JOIN app_role rl ON rl.tenant_id=g.tenant_id AND rl.id=g.role_id
          JOIN member gm ON gm.tenant_id=g.tenant_id AND gm.id=g.member_id AND gm.status='ACTIVE' AND gm.employed=1
          WHERE g.tenant_id=? AND (g.expires_at IS NULL OR g.expires_at>?)
            AND (g.scope_id=0 OR (rl.code<>'ADMIN' AND EXISTS (SELECT 1 FROM dictionary root
              WHERE root.tenant_id=g.tenant_id AND root.kind='departments' AND root.active=1 AND root.id=g.scope_id)))
          UNION DISTINCT
          SELECT g.member_id,dep.id,g.role_id FROM grants_by_dept g
          JOIN dictionary dep ON dep.parent_id=g.scope_id AND dep.tenant_id=?
          WHERE g.scope_id<>0 AND dep.kind='departments' AND dep.active=1
        )
        """;
    public static final Map<String,List<String>> ROLES=Map.of(
        "ADMIN",List.of("admin","org","audit"),
        "ORG",List.of("org"),
        "OWNER",List.of("assets","author"),
        "REVIEWER",List.of("review"),
        "TRANSLATOR",List.of("translate"),
        "PROOFREADER",List.of("translate","proofread"),
        "DISTRIBUTOR",List.of("distribute","track","assets"),
        "APPROVER",List.of("approve","track"),
        "SUPERVISOR",List.of("track"),
        "EMPLOYEE",List.of());
    private final Db db;
    public Access(Db db) { this.db=db; }

    public Set<Long> departments(long t,long root,boolean descendants) {
        return departments(t,Set.of(root),descendants);
    }
    public Set<Long> departments(long t,Collection<Long> roots,boolean descendants) {
        if(!descendants || roots.isEmpty()) return Set.copyOf(roots);
        return descendants(roots,db.all("SELECT id,parent_id FROM dictionary WHERE tenant_id=? AND kind='departments' AND active=1",t));
    }
    static Set<Long> descendants(long root,List<Row> all) {
        return descendants(Set.of(root),all);
    }
    public static Set<Long> descendants(Collection<Long> roots,List<Row> all) {
        var children=new HashMap<Long,List<Long>>();
        for(Row row:all)children.computeIfAbsent(row.n("parentId"),k->new ArrayList<>()).add(row.id());
        var results=new LinkedHashSet<>(roots);
        var queue=new ArrayDeque<>(roots);
        while(!queue.isEmpty())for(long child:children.getOrDefault(queue.remove(),List.of()))
            if(results.add(child))queue.add(child);
        return results;
    }

    public Actor actor(long t,long user,String request,String csrf) {
        Row member=db.find("SELECT id,name,department_id FROM member WHERE tenant_id=? AND id=? AND employed=1 AND status='ACTIVE'",t,user);
        if(member==null) throw login();
        var roles=new TreeSet<String>();
        Map<String,Set<Long>> permissions=new TreeMap<>();
        List<Row> tree=null;
        Map<Long,Set<Long>> expanded=new HashMap<>();
        for(Row row:db.all("""
            SELECT r.code,r.permissions,g.scope_id FROM role_grant g
            JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
            WHERE g.tenant_id=? AND g.member_id=? AND (g.expires_at IS NULL OR g.expires_at>?)
            """,t,user,db.now())) {
            long root=row.n("scopeId");
            if(root!=0 && !expanded.containsKey(root)) {
                if(tree==null)tree=db.all("SELECT id,parent_id FROM dictionary WHERE tenant_id=? AND kind='departments' AND active=1",t);
                expanded.put(root,tree.stream().anyMatch(d->d.id()==root)?descendants(root,tree):Set.of());
            }
            Set<Long> scope=root==0 ? Set.of(0L) : expanded.get(root);
            if(scope.isEmpty() || root!=0&&row.is("code","ADMIN"))continue;
            roles.add(row.s("code"));
            for(String p:db.strings(row.s("permissions"))) {
                if(root!=0 && p.equals("audit"))continue;
                permissions.computeIfAbsent(p,k->new TreeSet<>()).addAll(scope);
            }
        }
        Row sharing=db.one("""
            SELECT count(*) shares,COALESCE(MAX(c.can_edit),0) editable
            FROM collaboration c JOIN asset x ON x.tenant_id=c.tenant_id AND x.id=c.asset_id AND x.status='ACTIVE'
            WHERE c.tenant_id=? AND c.member_id=? AND c.revoked_at IS NULL AND (c.expires_at IS NULL OR c.expires_at>?)
            """,t,user,db.now());
        if(sharing.n("shares")>0)permissions.putIfAbsent("assets",Set.of(member.n("departmentId")));
        if(sharing.yes("editable"))permissions.put("upload",Set.of(member.n("departmentId")));
        return new Actor(t,user,member.s("name"),member.n("departmentId"),roles,permissions,request,csrf);
    }

    public Actor assignee(Actor sender,long user,String action,long department) {
        Actor target;
        try { target=actor(sender.tenant(),user,sender.request(),""); }
        catch(Failure e) { throw bad("处理人不可用，请选择本企业其他在岗成员"); }
        check(target.can(action,department),"处理人缺少所需角色或数据范围");
        return target;
    }
    public Row me(Actor a) {
        return db.one("""
            SELECT m.id,t.code tenant_code,t.name tenant_name,t.timezone tenant_timezone,m.employee_no,m.name,d.name department,m.timezone,m.language
            FROM member m JOIN tenant t ON t.id=m.tenant_id JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
            WHERE m.tenant_id=? AND m.id=?
            """,a.tenant(),a.id()).with("roles",a.roles(),"permissions",a.grants().keySet(),"csrf",a.csrf());
    }
}
