package cn.xulan.org;

import cn.xulan.core.*;
import cn.xulan.delivery.Eligibility;
import java.util.*;
import java.util.stream.Collectors;

/** A03-04. Expose the consequences of the edit, never the recipient's documents or approval text. */
final class MemberChanges {
    private final Db db;
    private final RoleAssignments assignments;
    private final Eligibility eligibility;
    MemberChanges(Db db,RoleAssignments assignments,Eligibility eligibility) {
        this.db=db;
        this.assignments=assignments;
        this.eligibility=eligibility;
    }

    Row review(Actor actor,Row old,Row next) {
        long t=actor.tenant(),id=old.id();
        List<String> changes=new ArrayList<>();
        var labels=new HashMap<Long,String>();
        Set<Long> ids=new TreeSet<>();
        for(Row m:List.of(old,next)) {
            ids.addAll(devices(m));
            for(String key:List.of("departmentId","jobId","regionId"))if(m.n(key)>0)ids.add(m.n(key));
        }
        var args=new ArrayList<Object>(List.of(t));
        args.addAll(ids);
        for(var d:db.all("SELECT id,name FROM dictionary WHERE tenant_id=? AND id IN "+Db.marks(ids),args.toArray()))
            labels.put(d.id(),d.s("name"));
        if(!old.is("name",next.s("name")))changes.add("姓名 "+old.s("name")+" → "+next.s("name"));
        if(old.n("managerId")!=next.n("managerId"))changes.add("主管 "+manager(actor,old)+" → "+manager(actor,next));
        for(String key:List.of("departmentId","jobId","regionId")) {
            if(old.n(key)==next.n(key))continue;
            String title=switch(key){case "departmentId"->"部门";case "jobId"->"岗位";default->"地区";};
            changes.add(title+" "+labels.getOrDefault(old.n(key),"未登记")+" → "+labels.getOrDefault(next.n(key),"未登记"));
        }
        if(!old.is("language",next.s("language")))changes.add("工作语言 "+language(old)+" → "+language(next));
        var previous=devices(old);
        var proposed=devices(next);
        if(!previous.equals(proposed)) {
            changes.add("服务设备新增 "+names(proposed,previous,labels)+"，移除 "+names(previous,proposed,labels));
        }
        boolean transfer=!previous.equals(proposed)||!old.is("language",next.s("language"))||
            old.n("departmentId")!=next.n("departmentId")||old.n("jobId")!=next.n("jobId")||
            old.n("regionId")!=next.n("regionId");
        next.put("serviceIds",proposed.stream().map(String::valueOf).collect(Collectors.joining(",")));
        return consequences(actor,Map.of(id,next)).get(id).with("fromDepartmentId",old.n("departmentId"),
            "toDepartmentId",next.n("departmentId"),"transfer",transfer,"changes",changes);
    }

    Map<Long,Row> consequences(Actor actor,Map<Long,Row> people) {
        if(people.isEmpty())return Map.of();
        long t=actor.tenant();
        var at=db.now();
        var ids=people.keySet();
        var grants=assignments.current(t,ids,at);
        var args=new ArrayList<Object>(List.of(t));
        args.addAll(ids);
        var approvals=db.all("SELECT id,reviewer_id FROM approval WHERE tenant_id=? AND status='PENDING' AND reviewer_id IN "+
            Db.marks(ids)+" ORDER BY id",args.toArray()).stream().collect(Collectors.groupingBy(r->r.n("reviewerId")));
        args.add(at);
        var shares=db.all("""
            SELECT c.id,c.member_id,c.can_edit,c.can_download,c.can_comment,c.expires_at FROM collaboration c
            JOIN asset x ON x.tenant_id=c.tenant_id AND x.id=c.asset_id AND x.status='ACTIVE'
            WHERE c.tenant_id=? AND c.member_id IN %s AND c.revoked_at IS NULL
              AND (c.expires_at IS NULL OR c.expires_at>?) ORDER BY c.id
            """.formatted(Db.marks(ids)),args.toArray()).stream().collect(Collectors.groupingBy(r->r.n("memberId")));
        var items=eligibility.impact(t,people);
        var output=new HashMap<Long,Row>();
        for(long id:ids)output.put(id,measure(actor,people.get(id),grants.getOrDefault(id,List.of()),
            shares.getOrDefault(id,List.of()),approvals.getOrDefault(id,List.of()),items.getOrDefault(id,List.of())));
        return output;
    }

    private Row measure(Actor actor,Row next,List<Directory.Grant> grants,List<Row> shares,List<Row> approvals,List<Row> items) {
        int active=0,revoked=0,unsigned=0,cancelled=0;
        Map<String,Integer> reasons=new TreeMap<>();
        for(var d:items) {
            boolean lose=!d.s("reason").isEmpty();
            if(lose)reasons.merge(d.s("reason"),1,Integer::sum);
            if(d.is("accessState","ACTIVE")) {
                active++;
                if(d.yes("required")&&d.get("receiptId")==null)unsigned++;
                if(lose)revoked++;
            } else if(lose)cancelled++;
        }
        String hash=Db.digest(db.json(List.of(actor.tenant(),actor.id(),next,grants,shares,approvals,items)));
        return Row.of("impactHash",hash,"roles",grants.stream().map(Directory.Grant::code).distinct().toList(),
            "shares",shares.size(),"approvals",approvals.size(),"grants",active,"unsigned",unsigned,
            "revoked",revoked,"pendingChanges",cancelled,"reasons",reasons);
    }

    private String manager(Actor actor,Row m) {
        if(m.n("managerId")==0)return "未指定";
        Row person=db.one("SELECT name,department_id FROM member WHERE tenant_id=? AND id=?",actor.tenant(),m.n("managerId"));
        return actor.can("org",person.n("departmentId"))?person.s("name"):"其他部门主管";
    }
    private static Set<Long> devices(Row m) {
        var ids=new TreeSet<Long>();
        if(m.get("deviceIds") instanceof List<?> values)for(Object v:values)ids.add(((Number)v).longValue());
        return ids;
    }
    private static String language(Row r){return r.s("language").isBlank()?"未登记":r.s("language");}
    private static String names(Set<Long> base,Set<Long> other,Map<Long,String> labels) {
        var names=base.stream().filter(d->!other.contains(d)).map(d->labels.getOrDefault(d,"#"+d)).toList();
        if(names.size()>5)return String.join("、",names.subList(0,5))+" 等 "+names.size()+" 项";
        return names.isEmpty()?"无":String.join("、",names);
    }
}
