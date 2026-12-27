package cn.xulan.delivery;

import cn.xulan.core.Row;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Counts are computed from the same scoped rows that the operator can inspect. */
public final class BatchStats {
    private BatchStats() {}
    private static final List<String> ORDER=List.of("BLOCK","HELD","READY","KEEP","EXCLUDE");
    private static final List<String> COUNTS=List.of("original","current","ready","held","kept","excluded","blocked",
        "delivered","failed","cancelled","signed","opened","overdue","recalled","toRemind","requiredSent","requiredCurrent",
        "active","pending","unsigned","expired","replaced","noticeFailed","late","downloaded","retiredLinks","gaps","readyReplacing",
        "openedUnsigned","expiredUnsigned","remindNow");
    public static boolean knownMetric(String key) {return COUNTS.contains(key);}
    private record Counter(Row totals,List<String> matches,long weight) {
        void add(String key,boolean hit) {
            if(!hit) return;
            totals.put(key,totals.n(key)+weight);
            if(matches!=null)matches.add(key);
        }
    }
    private static boolean retiring(Row r){
        return r.yes("hasRetiring")||r.get("retiring") instanceof Collection<?> ids&&!ids.isEmpty();
    }
    static Double ratio(long numerator,long denominator) {
        return denominator==0?null:Math.round(numerator*1000.0/denominator)/10.0;
    }
    public static boolean remindable(Row r) {
        return r.is("delivery","DELIVERED") && r.yes("required") && r.is("access","ACTIVE") && r.get("signedAt")==null;
    }
    private static boolean any(List<Row> l,Predicate<Row> test){return l.stream().anyMatch(test);}
    public static Row measure(List<Row> rows,boolean people,Instant now) {
        return measure(rows,people,now,false);
    }
    /** Annotate individual evidence only on a query, never in the original approval/preview. */
    public static Row details(List<Row> rows,Instant now) {
        Row items=measure(rows,false,now,true);
        Row people=measure(rows,true,now,true);
        return Row.of("obligationStats",items,"personStats",people);
    }
    private static Row measure(List<Row> rows,boolean people,Instant now,boolean evidence) {
        var groups=rows.stream().collect(Collectors.groupingBy(x->x.n("memberId"),LinkedHashMap::new,Collectors.toList()));
        Collection<List<Row>> units=people?groups.values():rows.stream().map(List::of).toList();
        return count(units,groups.size(),people,now,evidence,false);
    }
    /** Each SQL group represents obligations with identical metric inputs, not distinct people. */
    static Row grouped(List<Row> rows,long candidates,Instant now) {
        return count(rows.stream().map(List::of).toList(),candidates,false,now,false,true);
    }
    private static Row count(Collection<List<Row>> units,long candidates,boolean people,Instant now,boolean evidence,boolean grouped) {
        Row s=Row.of("candidates",candidates,"unit",people?"people":"obligations");
        for(String key:COUNTS)s.put(key,0);
        for(var lines:units) {
            List<String> matches=evidence?new ArrayList<>():null;
            var counter=new Counter(s,matches,grouped?lines.getFirst().n("weight"):1);
            String primary=ORDER.stream().filter(res->any(lines,x->x.is("result",res))).findFirst().orElse("");
            counter.add("ready",primary.equals("READY"));
            counter.add("kept",primary.equals("KEEP"));
            counter.add("excluded",primary.equals("EXCLUDE"));
            counter.add("blocked",primary.equals("BLOCK"));
            counter.add("gaps",any(lines,x->x.yes("gap")&&x.is("delivery","NONE","HELD")));
            counter.add("retiredLinks",any(lines,x->!x.is("delivery","CANCELLED")&&retiring(x)));
            var initial=lines.stream().filter(x->x.is("result","READY","HELD")).toList();
            if(initial.isEmpty()) {
                annotate(lines,people,matches);
                continue;
            }
            counter.add("original",true);
            var current=initial.stream().filter(x->!x.is("delivery","CANCELLED")).toList();
            counter.add("cancelled",current.isEmpty());
            if(current.isEmpty()) {
                annotate(lines,people,matches);
                continue;
            }
            counter.add("current",true);
            boolean required=any(current,x->x.yes("required"));
            boolean sent=current.stream().allMatch(x->x.is("delivery","DELIVERED"));
            boolean signed=required&&current.stream().allMatch(x->!x.yes("required")||x.get("signedAt")!=null);
            counter.add("delivered",sent);
            counter.add("signed",signed);
            counter.add("requiredSent",required&&sent);
            counter.add("requiredCurrent",required);
            counter.add("unsigned",required&&sent&&!signed);
            counter.add("opened",any(current,x->x.get("openedAt")!=null));
            counter.add("downloaded",any(current,x->x.get("downloadedAt")!=null));
            counter.add("active",any(current,x->x.is("access","ACTIVE")));
            counter.add("held",any(current,x->x.is("delivery","HELD")||x.is("delivery","NONE")&&x.is("result","HELD")));
            counter.add("pending",any(current,x->x.is("delivery","PENDING")));
            counter.add("failed",any(current,x->x.is("delivery","FAILED")));
            counter.add("noticeFailed",any(current,x->x.is("notice","FAILED")));
            counter.add("recalled",any(current,x->x.is("access","REVOKED")));
            counter.add("expired",any(current,x->x.is("access","EXPIRED")));
            counter.add("replaced",any(current,x->x.is("access","REPLACED")));
            counter.add("readyReplacing",primary.equals("READY")&&any(current,x->x.is("result","READY")&&retiring(x)));
            counter.add("openedUnsigned",any(current,x->x.yes("required")&&x.get("openedAt")!=null&&x.get("signedAt")==null));
            counter.add("expiredUnsigned",any(current,x->x.yes("required")&&x.is("access","EXPIRED")&&x.get("signedAt")==null));
            counter.add("remindNow",any(current,x->x.yes("canRemind")));
            counter.add("toRemind",any(current,BatchStats::remindable));
            counter.add("overdue",any(current,x->overdue(x,now)));
            counter.add("late",any(current,x->x.containsKey("signedLate")?x.yes("signedLate"):
                x.get("dueAt")!=null && x.get("signedAt")!=null && !x.instant("signedAt").isBefore(x.instant("dueAt"))));
            annotate(lines,people,matches);
        }
        return s.with("coverage",ratio(s.n("delivered"),s.n("current")),"signRate",ratio(s.n("signed"),s.n("requiredSent")),
            "completion",ratio(s.n("signed"),s.n("requiredCurrent")));
    }
    private static boolean overdue(Row line,Instant now) {
        if(line.containsKey("dueWhileValid"))
            return line.yes("required")&&line.get("signedAt")==null&&line.yes("dueWhileValid");
        Instant due=line.instant("dueAt");
        if(!line.yes("required")||due==null||line.get("signedAt")!=null||now.isBefore(due))return false;
        Instant ended=line.instant("endedAt"),expires=line.instant("endsAt");
        // Revocation cannot start an overdue period, but must not erase one that already existed.
        return (ended==null||!ended.isBefore(due))&&(expires==null||!expires.isBefore(due));
    }
    private static void annotate(List<Row> lines,boolean people,List<String> hits) {
        if(hits==null)return;
        if(!people) {
            lines.getFirst().put("obligationMetrics",hits);
            return;
        }
        // A person counts as signed only after every current obligation has a receipt.
        // A cancelled sibling must not appear among this person's delivered records.
        for(Row line:lines) {
            var individual=(Collection<?>)line.get("obligationMetrics");
            line.put("personMetrics",hits.stream().filter(individual::contains).toList());
        }
    }
}
