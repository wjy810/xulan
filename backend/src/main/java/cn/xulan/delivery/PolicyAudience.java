package cn.xulan.delivery;

import cn.xulan.core.*;
import cn.xulan.identity.Access;
import java.util.*;

import static cn.xulan.core.Failure.*;

/** The management department is a ceiling. Named candidates never escape it. */
public record PolicyAudience(List<Long> departmentIds,boolean includeChildren,List<Long> memberIds,
                             List<Long> excludeIds,List<Long> jobIds,List<Long> regionIds,List<Long> deviceIds) {
    public PolicyAudience {
        departmentIds=Rules.validIds(departmentIds);
        memberIds=Rules.validIds(memberIds);
        excludeIds=Rules.validIds(excludeIds);
        jobIds=Rules.validIds(jobIds);
        regionIds=Rules.validIds(regionIds);
        deviceIds=Rules.validIds(deviceIds);
    }

    static PolicyAudience read(Db db,Row policy) {
        return policy.get("audience")==null?null:db.parse(policy.s("audience"),PolicyAudience.class);
    }

    // A region-only template searches its management department, with the region remaining mandatory.
    List<Long> roots(long management) {
        return departmentIds.isEmpty()&&memberIds.isEmpty()&&!regionIds.isEmpty()?List.of(management):departmentIds;
    }

    private static void dictionary(Db db,long t,String kind,List<Long> ids,String label) {
        if(ids.isEmpty())return;
        var args=new ArrayList<Object>(List.of(t,kind));args.addAll(ids);
        check(db.count("SELECT COUNT(*) FROM dictionary WHERE tenant_id=? AND kind=? AND active=1 AND id IN "+
                Db.marks(ids),args.toArray())==ids.size(),label+"包含不可用条目，请重新选择");
    }

    void validate(Db db,Access access,Actor a,Long management,boolean draft) {
        long t=a.tenant();
        check(draft||!departmentIds.isEmpty()||!memberIds.isEmpty()||!regionIds.isEmpty(),"请选择候选部门、地区或指定人员");
        check(Collections.disjoint(new HashSet<>(memberIds),excludeIds),"同一成员不能同时列为指定人员和明确排除");
        dictionary(db,t,"departments",departmentIds,"候选部门");
        dictionary(db,t,"jobs",jobIds,"岗位");
        dictionary(db,t,"regions",regionIds,"地区");
        dictionary(db,t,"devices",deviceIds,"设备");
        var boundary=management==null?Set.<Long>of():access.departments(t,management,true);
        for(long id:departmentIds)a.require("distribute",id);
        check(management==null||boundary.containsAll(departmentIds),"候选部门必须在策略管理部门范围内");
        var people=new LinkedHashSet<>(memberIds);people.addAll(excludeIds);
        if(people.isEmpty())return;
        var args=new ArrayList<Object>(List.of(t));args.addAll(people);
        var selected=db.all("SELECT id,department_id FROM member WHERE tenant_id=? AND id IN "+Db.marks(people),args.toArray());
        allow(selected.size()==people.size());
        for(Row person:selected){
            a.require("distribute",person.n("departmentId"));
            check(management==null||boundary.contains(person.n("departmentId")),"指定或排除人员必须在策略管理部门范围内");
        }
    }

    static boolean within(List<Long> chosen,List<Long> limit) {
        return limit.isEmpty()||!chosen.isEmpty()&&new HashSet<>(limit).containsAll(chosen);
    }
    void requireSubset(Rules r) {
        check(within(r.jobIds(),jobIds),"岗位条件不得超出策略范围");
        check(within(r.regionIds(),regionIds),"地区条件不得超出策略范围");
        check(within(r.deviceIds(),deviceIds),"设备条件不得超出策略范围，通用资料请使用未限定设备的策略");
        check(new HashSet<>(r.excludeIds()).containsAll(excludeIds),"不得移除策略要求排除的人员");
    }

    // Keep the named lists private when a person moves outside the caller's scope.
    // Used by the list, direct access, and command replay. The fixed table alias is p.
    public static String visible(Actor a,List<Object> args) {
        a.require("distribute");
        if(a.can("distribute",0))return "TRUE";
        var scope=a.scope("distribute");
        String marks=Db.marks(scope);
        args.addAll(scope);args.add(a.id());args.addAll(scope);args.addAll(scope);
        return """
            ((p.department_id IS NULL OR p.department_id IN %s) AND (p.draft=0 OR p.owner_id=?)
              AND (p.audience IS NULL OR (
                NOT EXISTS (SELECT 1 FROM JSON_TABLE(p.audience,'$.departmentIds[*]' COLUMNS(dept BIGINT PATH '$')) dep
                  WHERE dep.dept NOT IN %s)
                AND NOT EXISTS (
                  SELECT 1 FROM JSON_TABLE(JSON_MERGE_PRESERVE(p.audience->'$.memberIds',p.audience->'$.excludeIds'),
                    '$[*]' COLUMNS(mid BIGINT PATH '$')) named
                  LEFT JOIN member m ON m.tenant_id=p.tenant_id AND m.id=named.mid
                  WHERE m.id IS NULL OR m.department_id NOT IN %s))))
            """.formatted(marks,marks,marks);
    }
}
