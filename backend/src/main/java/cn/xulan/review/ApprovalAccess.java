package cn.xulan.review;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.stereotype.Component;
import static cn.xulan.core.Failure.*;

/** The same effective permissions apply to approval details and saved command results. */
@Component
public class ApprovalAccess {
    private final Db db;
    public ApprovalAccess(Db db) { this.db=db; }

    public static String permission(String type) {
        return switch(type){
            case "SOURCE"->"review";
            case "TRANSLATION"->"proofread";
            case "BATCH","SUPPLEMENT"->"approve";
            default->throw bad("审批类型无效");
        };
    }
    static String applicantPermission(String type) {
        return switch(type) { case "SOURCE"->"author"; case "TRANSLATION"->"translate"; default->"distribute"; };
    }
    public void requireApplicant(Actor a,Row p,Row snapshot) {
        allow(a.id()==p.n("applicantId"));
        Row current=db.one("SELECT owner_id,department_id FROM asset WHERE tenant_id=? AND id=?",a.tenant(),p.n("assetId"));
        a.require(applicantPermission(p.s("type")),current.n("departmentId"));
        switch(p.s("type")) {
            case "SOURCE"->allow(current.n("ownerId")==a.id());
            case "TRANSLATION"->allow(db.count("SELECT count(*) FROM translation WHERE tenant_id=? AND id=? AND translator_id=?",
                a.tenant(),p.n("targetId"),a.id())==1);
            default->requireScope(a,"distribute",snapshot);
        }
    }
    public void requireParticipant(Actor a,Row r,Row snap) {
        if(a.id()==r.n("applicantId"))requireApplicant(a,r,snap);
        else {
            allow(a.id()==r.n("reviewerId"));
            a.require(permission(r.s("type")),db.count("SELECT department_id FROM asset WHERE tenant_id=? AND id=?",a.tenant(),r.n("assetId")));
            if(r.is("type","BATCH","SUPPLEMENT"))requireScope(a,"approve",snap);
        }
    }
    public void requireScope(Actor a,String permission,Row snapshot) {
        if (a.scope(permission).contains(0L)) return;
        Set<Long> members=new TreeSet<>();
        for(Row row:db.rows(db.json(snapshot.get("rows")))) {
            a.require(permission,row.n("departmentId"));
            members.add(row.n("memberId"));
        }
        if(members.isEmpty())return;
        var args=new ArrayList<Object>(List.of(a.tenant()));args.addAll(members);
        var people=db.all("SELECT department_id FROM member WHERE tenant_id=? AND id IN "+Db.marks(members),args.toArray());
        allow(people.size()==members.size());
        for(Row person:people)a.require(permission,person.n("departmentId"));
    }
}
