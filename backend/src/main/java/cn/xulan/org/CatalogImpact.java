package cn.xulan.org;

import cn.xulan.core.*;
import java.util.*;
import java.util.stream.Collectors;

import static cn.xulan.core.Failure.*;

/** Read only the caller's catalog scope. The preview and the write use the same calculation. */
final class CatalogImpact {
    private final Db db;
    CatalogImpact(Db db) { this.db=db; }

    record Review(Row view, List<Long> recheck) {}

    private static boolean global(Actor a) {
        return a.scope("org").contains(0L);
    }
    static void requireEditor(Actor a,String kind) {
        if(kind.equals("departments")) a.require("org");
        else allow(global(a) || kind.equals("categories") && a.scope("author").contains(0L));
    }

    private List<Row> nodes(Actor a,String kind) {
        var args=new ArrayList<Object>(List.of(a.tenant(),kind));
        String scope="";
        if(kind.equals("departments") && !global(a)) {
            if(a.scope("org").isEmpty())return List.of();
            scope=" AND d.id IN "+Db.marks(a.scope("org"));
            args.addAll(a.scope("org"));
        }
        var items=db.all("""
            SELECT d.id,d.code,d.name,d.parent_id,d.active,d.leader_id,m.name leader,
                m.department_id leader_department,m.employed leader_employed,m.status leader_status
            FROM dictionary d LEFT JOIN member m ON m.tenant_id=d.tenant_id AND m.id=d.leader_id
            WHERE d.tenant_id=? AND d.kind=?
            """+scope+" ORDER BY d.id",args.toArray());
        for(var item:items) {
            boolean hidden=item.get("leaderId")!=null && !a.can("org",item.n("leaderDepartment"));
            if(hidden)item.with("leader",null,"leaderId",null);
            item.with("leaderRestricted",hidden,"leaderUnavailable",!hidden&&item.get("leaderId")!=null&&
                (!item.yes("leaderEmployed")||!item.is("leaderStatus","ACTIVE")));
            item.without("leaderEmployed","leaderDepartment","leaderStatus");
        }
        return items;
    }

    private static String memberJoin(String kind) {
        return switch(kind) {
            case "departments" -> "JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.department_id";
            case "jobs" -> "JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.job_id";
            case "regions" -> "JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.id=m.region_id";
            case "languages" -> "JOIN dictionary d ON d.tenant_id=m.tenant_id AND d.code=m.language";
            case "devices","products" -> """
                JOIN service_device s ON s.tenant_id=m.tenant_id AND s.member_id=m.id
                JOIN dictionary v ON v.tenant_id=m.tenant_id AND v.id=s.device_id AND v.kind='devices'
                JOIN dictionary d ON d.tenant_id=v.tenant_id AND d.id="""+(kind.equals("products")?"v.parent_id":"v.id");
            default -> throw bad("该字典没有成员关联");
        };
    }

    private static Map<Long,Long> quantities(List<Row> rows) {
        return rows.stream().collect(Collectors.toMap(Row::id,r->r.n("qty")));
    }
    Row overview(Actor a,String kind,long version) {
        if(kind.equals("categories")) allow(a.has("org")||a.has("author"));
        else a.require("org");
        boolean all=global(a);
        boolean canEdit=all || kind.equals("departments") || kind.equals("categories")&&a.scope("author").contains(0L);
        List<Row> items=nodes(a,kind);
        Map<Long,Long> people=Map.of(), revisions=Map.of(), assets=Map.of();
        if(!kind.equals("categories") && !a.scope("org").isEmpty()) {
            var args=new ArrayList<Object>(List.of(a.tenant(),kind));
            String scope="";
            if(!all) {
                scope=" AND m.department_id IN "+Db.marks(a.scope("org"));
                args.addAll(a.scope("org"));
            }
            people=quantities(db.all("SELECT d.id,COUNT(DISTINCT m.id) qty FROM member m "+memberJoin(kind)+
                " WHERE m.tenant_id=? AND m.employed=1 AND d.kind=?"+scope+" GROUP BY d.id",args.toArray()));
        }
        if(all && kind.equals("devices")) revisions=quantities(db.all("""
            SELECT rd.device_id id,COUNT(DISTINCT rd.revision_id) qty FROM revision_device rd
            JOIN revision r ON r.tenant_id=rd.tenant_id AND r.id=rd.revision_id
            WHERE rd.tenant_id=? AND r.status<>'ARCHIVED' GROUP BY rd.device_id
            """,a.tenant()));
        if(all && (kind.equals("departments") || kind.equals("categories"))) {
            String key=kind.equals("categories")?"category_id":"department_id";
            assets=quantities(db.all("SELECT "+key+" id,COUNT(*) qty FROM asset WHERE tenant_id=? AND status='ACTIVE' AND "+
                key+" IS NOT NULL GROUP BY "+key,a.tenant()));
        }
        String childKind=kind.equals("products")?"devices":kind;
        var children=quantities(db.all("SELECT parent_id id,COUNT(*) qty FROM dictionary WHERE tenant_id=? AND kind=? AND active=1 GROUP BY parent_id",a.tenant(),childKind));
        for(Row row:items) {
            row.with("people",people.getOrDefault(row.id(),0L),"children",children.getOrDefault(row.id(),0L),
                "revisions",all?revisions.getOrDefault(row.id(),0L):null,
                "assets",all?assets.getOrDefault(row.id(),0L):null,
                "parentId",row.n("parentId")==0?null:row.n("parentId"));
        }
        return Row.of("items",items,"canCreate",canEdit,"global",all,"version",version);
    }

    private static Set<Long> ancestors(Map<Long,Row> tree,long parent) {
        var ids=new LinkedHashSet<Long>();
        while(parent>0 && tree.containsKey(parent)) {
            check(ids.add(parent),"不能将节点移动到自身或其后代节点下");
            parent=tree.get(parent).n("parentId");
        }
        return ids;
    }

    private static String path(Map<Long,Row> tree,long parent,String name) {
        List<String> names=new ArrayList<>(ancestors(tree,parent).stream().map(id->tree.get(id).s("name")).toList());
        Collections.reverse(names);
        names.add(name);
        return String.join(" / ",names);
    }

    private static Set<Long> descendants(Map<Long,Row> tree,long id) {
        Map<Long,List<Long>> children=new HashMap<>();
        for(Row node:tree.values())children.computeIfAbsent(node.n("parentId"),k->new ArrayList<>()).add(node.id());
        var result=new TreeSet<Long>();
        var queue=new ArrayDeque<Long>();
        queue.add(id);
        while(!queue.isEmpty()) {
            long current=queue.remove();
            if(result.add(current))queue.addAll(children.getOrDefault(current,List.of()));
        }
        return result;
    }

    Long leader(Actor a,String kind,Long requested) {
        if(requested==null||requested==0L)return null;
        check(kind.equals("departments"),"只有部门可设置负责人");
        Row m=db.find("SELECT id,department_id FROM member WHERE tenant_id=? AND id=? AND employed=1 AND status='ACTIVE'",a.tenant(),requested);
        check(m!=null&&a.can("org",m.n("departmentId")),"请选择管理范围内的在岗负责人");
        return requested;
    }

    private static Map<Long,Row> indexed(List<Row> rows) {
        Map<Long,Row> result=new TreeMap<>();
        for(var r:rows)result.put(r.id(),r);
        return result;
    }

    Review calculate(Actor a,String kind,Row node,Directory.DictInput in,long version,List<String> blockers,boolean lock) {
        long t=a.tenant(), id=node.id(), oldParent=node.n("parentId"), parent=in.parentId()==null?0:in.parentId();
        boolean department=kind.equals("departments"), moving=parent!=oldParent;
        boolean active=in.active()==null||in.active();
        String name=required(in.name(),100,"名称");
        var tree=indexed(nodes(a,kind));
        var parents=kind.equals("devices")?indexed(nodes(a,"products")):tree;
        var ids=department||kind.equals("categories")?descendants(tree,id):Set.of(id);
        var oldAncestors=ancestors(parents,oldParent);
        var newAncestors=ancestors(parents,parent);
        check(!newAncestors.contains(id),"不能移入自身或子节点");
        var leader=in.leaderId()==null?node.nullable("leaderId"):leader(a,kind,in.leaderId());
        String leaderName=null;
        if(leader!=null) {
            var m=db.one("SELECT name,department_id FROM member WHERE tenant_id=? AND id=?",t,leader);
            if(a.can("org",m.n("departmentId")))leaderName=m.s("name");
        }
        String forUpdate=lock?" FOR UPDATE":"";
        var candidates=new ArrayList<Row>();
        if(!kind.equals("categories")) {
            var args=new ArrayList<Object>(List.of(t,kind));args.addAll(ids);
            candidates.addAll(db.all("SELECT m.id,m.version,m.department_id FROM member m "+memberJoin(kind)+
                " WHERE m.tenant_id=? AND d.kind=? AND m.employed=1 AND d.id IN "+Db.marks(ids)+" ORDER BY m.id,d.id"+forUpdate,args.toArray()));
        }
        var members=indexed(candidates);
        var edges=new ArrayList<Row>();
        long gain=0,loss=0;
        if(department && moving) {
            var changed=new TreeSet<>(oldAncestors);
            for(long ancestor:newAncestors)if(!changed.add(ancestor))changed.remove(ancestor);
            if(!changed.isEmpty()) {
                var args=new ArrayList<Object>(List.of(t,db.now()));args.addAll(changed);
                edges.addAll(db.all("""
                    SELECT g.member_id,g.role_id,g.scope_id,g.expires_at,r.permissions FROM role_grant g
                    JOIN app_role r ON r.tenant_id=g.tenant_id AND r.id=g.role_id
                    JOIN member m ON m.tenant_id=g.tenant_id AND m.id=g.member_id
                    WHERE g.tenant_id=? AND (g.expires_at IS NULL OR g.expires_at>?) AND m.employed=1
                    AND m.status='ACTIVE' AND JSON_LENGTH(r.permissions)>0 AND g.scope_id IN
                    """+Db.marks(changed)+" ORDER BY g.member_id,g.role_id,g.scope_id"+forUpdate,args.toArray()));
                for(Row edge:edges) {
                    if(oldAncestors.contains(edge.n("scopeId"))) loss++;
                    else {
                        gain++;
                        if(edge.n("memberId")==a.id())for(String action:db.strings(edge.s("permissions"))) {
                            allow(ids.stream().allMatch(d->a.can(action,d)));
                        }
                    }
                }
            }
        }
        List<Row> deliveries=List.of();
        if(!members.isEmpty() && department) {
            var args=new ArrayList<Object>(List.of(t));args.addAll(members.keySet());
            deliveries=db.all("""
                SELECT d.id,d.batch_id,d.member_id,d.status,g.status access_state FROM delivery d
                LEFT JOIN access_grant g ON g.tenant_id=d.tenant_id AND g.delivery_id=d.id
                WHERE d.tenant_id=? AND (g.status='ACTIVE' OR d.status IN ('PENDING','HELD','FAILED'))
                AND d.member_id IN
                """+Db.marks(members.keySet())+" ORDER BY d.id"+forUpdate,args.toArray());
        }
        long childCount=kind.equals("products")
            ?db.count("SELECT COUNT(*) FROM dictionary WHERE tenant_id=? AND kind='devices' AND parent_id=? AND active=1",t,id)
            :tree.values().stream().filter(x->x.n("parentId")==id&&x.yes("active")).count();
        List<Row> assets=List.of();
        if(global(a) && (department || kind.equals("categories"))) {
            String key=department?"department_id":"category_id";
            var args=new ArrayList<Object>(List.of(t));args.addAll(ids);
            assets=db.all("SELECT id FROM asset WHERE tenant_id=? AND status='ACTIVE' AND "+key+" IN "+Db.marks(ids)+" ORDER BY id",args.toArray());
        }
        long revisions=kind.equals("devices")?db.count("""
            SELECT COUNT(*) FROM revision_device rd JOIN revision r ON r.tenant_id=rd.tenant_id AND r.id=rd.revision_id
            WHERE rd.tenant_id=? AND rd.device_id=? AND r.status<>'ARCHIVED'
            """,t,id):0;
        Row view=Row.of("fromPath",path(parents,oldParent,node.s("name")),"toPath",path(parents,parent,name),
            "members",members.size(),"grantsLost",loss,"grantsGained",gain,"children",childCount,
            "affectedBatches",deliveries.stream().map(r->r.n("batchId")).distinct().count(),
            "affectedDeliveries",deliveries.size(),"leader",leaderName,"blockers",blockers,
            "assets",global(a)?assets.size():null,"revisions",global(a)?revisions:null);
        Row transition=Row.of("kind",kind,"node",node,"parent",parent,"active",active,"leaderId",leader,
            "version",version,"name",name,"reason",limited(in.reason(),500,"变更说明"));
        String checksum=Db.digest(db.json(List.of(t,a.id(),transition,ids,members.values(),edges,deliveries,assets,view)));
        view.put("impactHash",checksum);
        return new Review(view, department&&moving?deliveries.stream().map(r->r.n("memberId")).distinct().toList():List.of());
    }
}
