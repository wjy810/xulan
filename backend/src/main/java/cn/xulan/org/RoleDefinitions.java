package cn.xulan.org;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.xulan.core.Failure.*;

/** A04-01. The definition changes for all its holders. Their distinct roots and expiries are preserved. */
@Service
public class RoleDefinitions {
    public record Input(String name,String code,List<String> permissions,long version,String reason,String impactHash) {}
    private final Db db;
    private final Actions actions;
    private final Access access;

    public RoleDefinitions(Db db,Actions actions,Access access){this.db=db;this.actions=actions;this.access=access;}

    private Row role(Actor a,long id,boolean lock) {
        a.require("admin",0);
        return db.one("SELECT id,code,name,permissions,builtin,version FROM app_role WHERE tenant_id=? AND id=?"+
            (lock?" FOR UPDATE":""),a.tenant(),id);
    }

    @Transactional(readOnly=true)
    public Row members(Actor a,long id,int page,int size) {
        role(a,id,false);
        String from="""
            FROM member m JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id
            WHERE m.tenant_id=? AND m.employed=1 AND EXISTS(SELECT 1 FROM role_grant g
              WHERE g.tenant_id=m.tenant_id AND g.member_id=m.id AND g.role_id=? AND (g.expires_at IS NULL OR g.expires_at>?))
            """;
        var at=db.now();
        Row result=db.page("m.id,m.employee_no,m.name,d.name department,m.status",from,"m.id",List.of(a.tenant(),id,at),page,size);
        @SuppressWarnings("unchecked") List<Row> rows=(List<Row>)result.get("items");
        if(!rows.isEmpty()) {
            var args=new ArrayList<Object>(List.of(a.tenant(),id,at));
            Map<Long,List<Row>> scopes=new HashMap<>();
            for(Row row:rows){args.add(row.id());scopes.put(row.id(),new ArrayList<>());row.put("scopes",scopes.get(row.id()));}
            for(Row entry:db.all("""
                SELECT g.member_id,g.scope_id,IF(g.scope_id=0,'全企业',d.name) scope,g.expires_at
                FROM role_grant g LEFT JOIN dictionary d ON d.tenant_id=g.tenant_id AND d.id=g.scope_id
                WHERE g.tenant_id=? AND g.role_id=? AND (g.expires_at IS NULL OR g.expires_at>?) AND g.member_id IN
                """+Db.marks(rows)+" ORDER BY g.scope_id",args.toArray()))
                scopes.get(entry.n("memberId")).add(entry.without("memberId"));
        }
        return result;
    }

    @Transactional(readOnly=true)
    public Row preview(Actor a,long id,Input input){return measure(a,role(a,id,false),input);}

    private Row measure(Actor a,Row role,Input in) {
        check(!role.yes("builtin"),"内置角色不可修改，请复制为自定义角色");
        check(role.is("code",in.code()),"角色编码不可变更");
        if(role.n("version")!=in.version())throw stale();
        String name=required(in.name(),80,"角色名称");
        var before=new TreeSet<>(db.strings(role.s("permissions")));
        var after=new TreeSet<>(Directory.permissions(in.permissions()));
        var more=new TreeSet<>(after);more.removeAll(before);
        var less=new TreeSet<>(before);less.removeAll(after);
        if(more.contains("audit"))check(db.count("""
            SELECT COUNT(*) FROM role_grant WHERE tenant_id=? AND role_id=? AND scope_id<>0
              AND (expires_at IS NULL OR expires_at>?)
            """,a.tenant(),role.id(),db.now())==0,"角色仍有部门授权，不能加入企业审计权限");
        var grants=db.all("""
            SELECT g.member_id,g.scope_id,g.expires_at,m.department_id,m.status
            FROM role_grant g JOIN member m ON m.tenant_id=g.tenant_id AND m.id=g.member_id
            WHERE g.tenant_id=? AND g.role_id=? AND m.employed=1 AND (g.expires_at IS NULL OR g.expires_at>?)
            ORDER BY g.member_id,g.scope_id
            """,a.tenant(),role.id(),db.now());
        var tree=db.all("""
            SELECT d.id,d.parent_id,d.name,count(m.id) people FROM dictionary d
            LEFT JOIN member m ON m.tenant_id=d.tenant_id AND m.department_id=d.id AND m.employed=1
            WHERE d.tenant_id=? AND d.kind='departments' AND d.active=1
            GROUP BY d.id,d.parent_id,d.name ORDER BY d.id
            """,a.tenant());
        var roots=new TreeSet<Long>();
        var holders=new TreeSet<Long>();
        for(Row g:grants){roots.add(g.n("scopeId"));holders.add(g.n("memberId"));}
        var covered=Access.descendants(roots,tree);
        var departments=tree.stream().filter(row->roots.contains(0L)||covered.contains(row.id())).toList();
        String hash=Db.digest(db.json(List.of(a.tenant(),a.id(),role.id(),role.n("version"),name,before,after,grants,departments)));
        return Row.id(role.id()).with("name",name,"permissions",after,"added",more,"removed",less,
            "affectedMembers",holders.size(),"departments",departments,"impactHash",hash);
    }

    public Row save(Actor a,long id,Input in) {
        a.require("admin",0);
        return actions.run(a,"role:edit:"+id,in,()->{
            db.one("SELECT id FROM tenant WHERE id=? FOR UPDATE",a.tenant());
            access.actor(a.tenant(),a.id(),a.request(),"").require("admin",0);
            Row role=role(a,id,true);
            Row impact=measure(a,role,in);
            if(!impact.is("impactHash",in.impactHash()))throw stale();
            String reason=required(in.reason(),500,"权限调整原因");
            changed(db.update("""
                UPDATE app_role SET name=?,permissions=?,version=version+1
                WHERE tenant_id=? AND id=? AND version=? AND builtin=0
                """,impact.s("name"),db.json(impact.get("permissions")),a.tenant(),id,in.version()));
            actions.log(a,"ROLE",id,"更新自定义角色",role.s("name")+" → "+impact.s("name")+" · 新增 "+impact.s("added")+
                " · 取消 "+impact.s("removed")+" · 持有人 "+impact.n("affectedMembers"),reason);
            return Row.id(id).with("version",in.version()+1);
        });
    }
}
