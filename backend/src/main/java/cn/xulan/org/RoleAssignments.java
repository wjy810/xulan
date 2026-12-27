package cn.xulan.org;

import static cn.xulan.core.Failure.*;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import cn.xulan.org.Directory.Grant;
import cn.xulan.org.Directory.RoleAssignInput;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** A04. One grant is one role at one root. Changes to another source cannot widen it. */
final class RoleAssignments {
    private final Db db;
    private final Actions actions;
    private final Access access;
    private record Review(List<Grant> old, List<Grant> proposed, Map<String,Row> roles, Row impact) {}

    RoleAssignments(Db db, Actions actions, Access access) {
        this.db=db;
        this.actions=actions;
        this.access=access;
    }

    static void requireAnotherAdmin(Db db,long tenant,long id) {
        long available=db.count("""
            SELECT COUNT(DISTINCT m.id) FROM member m
            JOIN role_grant g ON g.tenant_id=m.tenant_id AND g.member_id=m.id
            JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
            WHERE m.tenant_id=? AND m.id<>? AND m.employed=1 AND m.status='ACTIVE'
              AND r.code='ADMIN' AND g.expires_at IS NULL AND g.scope_id=0
            """,tenant,id);
        if(available==0)throw conflict("LAST_ADMIN","请先指定另一名在岗、已激活且长期有效的企业管理员");
    }

    private Row target(Actor a,long id,boolean lock) {
        a.require("admin",0);
        if(lock)db.one("SELECT id FROM tenant WHERE id=? FOR UPDATE",a.tenant());
        Row m=db.one("SELECT id,employee_no,name,employed,status FROM member WHERE tenant_id=? AND id=?"+
            (lock?" FOR UPDATE":""),a.tenant(),id);
        check(m.yes("employed"),"已离职人员不能分配业务角色");
        return m;
    }

    List<Grant> current(long t,long id,Instant at) {
        return current(t,Set.of(id),at).getOrDefault(id,List.of());
    }
    Map<Long,List<Grant>> current(long t,Collection<Long> ids,Instant at) {
        var args=new ArrayList<Object>(List.of(t,at));
        args.addAll(ids);
        var grants=new HashMap<Long,List<Grant>>();
        for(Row r:db.all("""
            SELECT g.member_id,r.code,g.scope_id,g.expires_at FROM role_grant g
            JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
            WHERE g.tenant_id=? AND (g.expires_at IS NULL OR g.expires_at>?) AND g.member_id IN %s
            ORDER BY g.member_id,r.code,g.scope_id
            """.formatted(Db.marks(ids)),args.toArray())) {
            grants.computeIfAbsent(r.n("memberId"),k->new ArrayList<>())
                .add(new Grant(r.s("code"),r.n("scopeId"),r.instant("expiresAt")));
        }
        return grants;
    }

    private String baseline(Actor a,long id,List<Grant> grants) {
        return Db.digest(db.json(List.of(a.tenant(),id,grants)));
    }
    Row read(Actor a,long id) {
        target(a,id,false);
        var grants=current(a.tenant(),id,db.now());
        return Row.of("grants",grants,"baseline",baseline(a,id,grants));
    }

    Row preview(Actor a,long id,RoleAssignInput input) {
        Row m=target(a,id,false);
        check(input!=null&&input.grants()!=null,"请按角色指定授权范围");
        return review(a,m,input,false).impact();
    }

    private static List<Grant> normalize(RoleAssignInput in,Instant at) {
        var proposed=new ArrayList<Grant>();
        if(in.grants()==null) {
            check(in.roles()!=null && in.baseline()==null && in.impactHash()==null,"请提交角色分配内容");
            for(String code:in.roles()) proposed.add(new Grant(code,in.scopeId()==null?0L:in.scopeId(),in.expiresAt()));
        } else {
            check(in.roles()==null&&in.scopeId()==null&&in.expiresAt()==null,"请逐条指定范围和期限");
            proposed.addAll(in.grants());
        }
        check(proposed.size()<=500,"单次最多分配 500 条授权");
        Map<String,Grant> unique=new TreeMap<>();
        for(var g:proposed) {
            check(g!=null && g.scopeId()!=null && g.scopeId()>=0,"请选择授权部门或全企业");
            String code=required(g.code(),40,"角色编码").toUpperCase(Locale.ROOT);
            check(!code.equals("ADMIN")||g.scopeId()==0,"企业管理员仅可授予全企业范围");
            Instant end=g.expiresAt()==null?null:g.expiresAt().truncatedTo(ChronoUnit.MILLIS);
            check(end==null||end.isAfter(at),"授权到期时间必须晚于当前时刻");
            Grant item=new Grant(code,g.scopeId(),end);
            Grant duplicate=unique.putIfAbsent(code+"/"+g.scopeId(),item);
            check(duplicate==null||duplicate.equals(item),"同一角色在同一部门有不同期限，请先消除冲突");
        }
        return List.copyOf(unique.values());
    }

    private Review review(Actor a,Row member,RoleAssignInput input,boolean write) {
        long t=a.tenant(),id=member.id();
        Instant at=db.now();
        List<Grant> proposed=normalize(input,at);
        boolean permanent=proposed.stream().anyMatch(g->g.code().equals("ADMIN")&&g.expiresAt()==null);
        if(!permanent && proposed.stream().anyMatch(g->g.code().equals("ADMIN")))requireAnotherAdmin(db,t,id);
        if(write)access.actor(t,a.id(),a.request(),"").require("admin",0);
        List<Grant> old=current(t,id,at);
        String baseline=baseline(a,id,old);
        boolean legacy=input.grants()==null;
        if(!legacy && !baseline.equals(input.baseline()))throw stale();
        if(!permanent && old.stream().anyMatch(g->g.code().equals("ADMIN")))requireAnotherAdmin(db,t,id);
        if(legacy)throw conflict("STALE_SNAPSHOT","请重新加载角色，逐条预览授权范围和有效期后确认");
        Map<String,Row> roles=new TreeMap<>();
        for(Row r:db.all("SELECT id,code,permissions FROM app_role WHERE tenant_id=?",t))roles.put(r.s("code"),r);
        List<Row> tree=db.all("""
            SELECT d.id,d.parent_id,d.name,COUNT(m.id) people FROM dictionary d
            LEFT JOIN member m ON m.tenant_id=d.tenant_id AND m.department_id=d.id AND m.employed=1
            WHERE d.tenant_id=? AND d.active=1 AND d.kind='departments'
            GROUP BY d.id,d.parent_id,d.name ORDER BY d.id
            """,t);
        Set<Long> ids=new TreeSet<>();
        for(Row d:tree)ids.add(d.id());
        for(Grant g:proposed) {
            check(roles.containsKey(g.code()),"所选角色不存在，请重新加载");
            check(g.scopeId()==0||!db.strings(roles.get(g.code()).s("permissions")).contains("audit"),
                  "含审计日志权限的角色仅可授予全企业范围，请另选不含审计权限的角色或移除此项");
            check(g.scopeId()==0 || ids.contains(g.scopeId()),"授权范围部门不存在或已停用");
        }
        var roots=new HashMap<Long,Set<Long>>();
        roots.put(0L,ids);
        var prior=rights(old,roles,tree,roots);
        var future=rights(proposed,roles,tree,roots);
        List<Row> changes=new ArrayList<>();
        long added=0,removed=0;
        for(Row d:tree) {
            var before=prior.getOrDefault(d.id(),Set.of());
            var after=future.getOrDefault(d.id(),Set.of());
            if(before.equals(after))continue;
            var more=new TreeSet<>(after);
            var less=new TreeSet<>(before);
            more.removeAll(before);
            less.removeAll(after);
            if(!more.isEmpty())added+=d.n("people");
            if(!less.isEmpty())removed+=d.n("people");
            changes.add(d.only("id","name","people").with("added",more,"removed",less));
        }
        int count=input.grants().size();
        Row impact=Row.of("duplicates",count-proposed.size(),"departments",changes,
            "addedMembers",added,"removedMembers",removed,
            "added",proposed.stream().filter(g->!old.contains(g)).toList(),
            "removed",old.stream().filter(g->!proposed.contains(g)).toList());
        String hash=Db.digest(db.json(List.of(baseline,member.s("status"),proposed,impact,future)));
        if(write&&!hash.equals(input.impactHash()))throw stale();
        return new Review(old,proposed,roles,impact.with("impactHash",hash));
    }

    private Map<Long,Set<String>> rights(List<Grant> grants,Map<String,Row> roles,List<Row> tree,Map<Long,Set<Long>> roots) {
        Map<Long,Set<String>> result=new TreeMap<>();
        for(var g:grants) {
            if(!roots.get(0L).contains(g.scopeId())&&g.scopeId()!=0)continue;
            var scope=roots.computeIfAbsent(g.scopeId(),k->Access.descendants(Set.of(k),tree));
            var permissions=new ArrayList<>(db.strings(roles.get(g.code()).s("permissions")));
            if(g.scopeId()!=0)permissions.remove("audit");
            for(long dept:scope)result.computeIfAbsent(dept,k->new TreeSet<>()).addAll(permissions);
        }
        return result;
    }

    Row save(Actor a,long id,RoleAssignInput input) {
        a.require("admin",0);
        check(input!=null,"请提交角色分配参数");
        String reason=required(input.reason(),500,"角色变更原因");
        return actions.run(a,"member_roles:"+id,input,()->{
            Row m=target(a,id,true);
            Review review=review(a,m,input,true);
            for(var g:review.old())if(!review.proposed().contains(g)) {
                changed(db.update("DELETE FROM role_grant WHERE tenant_id=? AND member_id=? AND role_id=? AND scope_id=?",
                    a.tenant(),id,review.roles().get(g.code()).id(),g.scopeId()));
                audit(a,m,g,"取消角色",reason);
            }
            for(var g:review.proposed())if(!review.old().contains(g)) {
                db.update("""
                    INSERT INTO role_grant(tenant_id,member_id,role_id,scope_id,expires_at)
                    VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE expires_at=?
                    """,a.tenant(),id,review.roles().get(g.code()).id(),g.scopeId(),g.expiresAt(),g.expiresAt());
                audit(a,m,g,"分配角色",reason);
            }
            return Row.id(id);
        });
    }

    private void audit(Actor a,Row m,Grant g,String action,String reason) {
        String scope=g.scopeId()==0?"全企业":"部门 "+g.scopeId();
        actions.log(a,"MEMBER",m.id(),action,m.s("employeeNo")+" · "+g.code()+" · "+scope+" · "+
            (g.expiresAt()==null?"长期有效":g.expiresAt().toString()),reason);
    }
}
