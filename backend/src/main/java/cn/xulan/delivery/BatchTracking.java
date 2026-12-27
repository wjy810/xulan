package cn.xulan.delivery;

import cn.xulan.core.Row;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import static cn.xulan.core.Failure.check;
import static cn.xulan.delivery.BatchQuery.Filter.present;

/** B08/B12 use the same immutable audience, delivery facts and clock for every projection. */
final class BatchTracking {
    private BatchTracking() {}

    private static final Set<String> RECEIPTS=Set.of("NOT_SENT","NOT_REQUIRED","UNOPENED","OPENED_UNSIGNED",
        "UNSIGNED","SIGNED","OVERDUE","LATE","NONE");
    private static final Set<String> NOTICES=Set.of("NONE","PENDING","SENT","FAILED","READ","UNREAD");
    private static final Map<String,String> PROBLEMS=Map.of(
        "blocked","BLOCKED","held","HELD","failed","DELIVERY_FAILED","noticeFailed","NOTICE_FAILED",
        "overdue","OVERDUE","expiredUnsigned","EXPIRED_UNSIGNED","recalled","REVOKED");
    private static final Set<String> ISSUE_TYPES=Set.of("DEVICE","LANGUAGE","ERROR","UNREADABLE","OTHER","COPY","CORRECTION");
    private static final Set<String> GROUPS=Set.of("ANY","NONE","UNRESOLVED","REVIEW");

    static void validate(BatchQuery.Filter filter) {
        check(!present(filter.receipt())||RECEIPTS.contains(filter.receipt()),"请选择有效的签收状态");
        check(!present(filter.notice())||NOTICES.contains(filter.notice()),"请选择有效的通知状态");
        check(!present(filter.exception())||PROBLEMS.containsValue(filter.exception())||
            GROUPS.contains(filter.exception())||ISSUE_TYPES.contains(filter.exception()),
            "请选择有效的异常类型");
    }

    static String remindSkip(Row row,boolean tracking,boolean authorized,Instant at) {
        if(!BatchStats.remindable(row)) {
            if(!row.is("delivery","DELIVERED"))return "NOT_SENT";
            if(!row.yes("required"))return "NOT_REQUIRED";
            if(row.get("signedAt")!=null)return "SIGNED";
            return "INACTIVE";
        }
        if(!tracking)return "CLOSED";
        if(!authorized)return "OUT_OF_SCOPE";
        return row.get("lastReminder")!=null&&row.instant("lastReminder").plus(Duration.ofHours(24)).isAfter(at)
            ?"RECENT":null;
    }

    private static String receipt(Row row) {
        if(!row.is("result","READY","HELD")||row.is("delivery","CANCELLED"))return "NONE";
        if(!row.is("delivery","DELIVERED"))return "NOT_SENT";
        if(!row.yes("required"))return "NOT_REQUIRED";
        if(row.get("signedAt")!=null)return "SIGNED";
        return row.get("openedAt")==null?"UNOPENED":"OPENED_UNSIGNED";
    }

    private static boolean matchesReceipt(Row row,BatchQuery.Filter filter) {
        if(!present(filter.receipt()))return true;
        var metrics=(Collection<?>)row.get("people".equals(filter.unit())?"personMetrics":"obligationMetrics");
        return switch(filter.receipt()) {
            case "SIGNED" -> metrics.contains("signed");
            case "UNSIGNED" -> metrics.contains("unsigned");
            case "OVERDUE" -> metrics.contains("overdue");
            case "LATE" -> metrics.contains("late");
            default -> row.is("receipt",filter.receipt());
        };
    }

    private static boolean matchesNotice(Row row,String filter) {
        if(!present(filter))return true;
        return switch(filter) {
            case "READ" -> row.is("notice","SENT")&&row.get("readAt")!=null;
            case "UNREAD" -> row.is("notice","SENT")&&row.get("readAt")==null;
            default -> row.is("notice",filter);
        };
    }

    private static boolean matchesException(Set<String> types,String filter) {
        if(!present(filter))return true;
        return switch(filter) {
            case "ANY" -> !types.isEmpty();
            case "NONE" -> types.isEmpty();
            default -> types.contains(filter);
        };
    }

    private static List<Row> choices(List<Row> rows,String key,String missing) {
        var values=new LinkedHashMap<Long,Row>();
        for(Row row:rows) {
            long id=row.n(key+"Id");
            String name=row.s(key);
            values.putIfAbsent(id,Row.id(id).with("name",id==0||name.isBlank()?missing:name));
        }
        return List.copyOf(values.values());
    }

    record Report(List<Row> rows,Row metrics,Row batchTotals,Row options,int openIssues) {}

    static Report report(List<Row> visible,List<Row> issues,BatchQuery.Filter filter,Instant at) {
        var options=Row.of("departments",choices(visible,"department","未登记部门"),
            "regions",choices(visible,"region","未登记地区"),"jobs",choices(visible,"job","未登记岗位"),
            "devices",choices(visible,"device","通用或未指定"),
            "languages",visible.stream().map(r->r.s("language")).filter(BatchQuery.Filter::present).distinct().toList());
        var whole=BatchStats.details(visible,at);
        var totals=Row.of("stats",whole.get("obligationStats"),"personStats",whole.get("personStats"),"openIssues",issues.size());
        // Decide whether a person has completed every obligation before narrowing to signed lines.
        var scope=visible.stream().filter(filter::matches).filter(filter::matchesTime).toList();
        var scoped=scope.size()==visible.size()?whole:BatchStats.details(scope,at);
        var byMember=issues.stream().collect(Collectors.groupingBy(i->i.n("memberId")));
        boolean specificIssue=present(filter.exception())&&ISSUE_TYPES.contains(filter.exception());
        var matchedIssues=new HashSet<Long>();
        var selected=new ArrayList<Row>();
        for(Row row:scope) {
            row.put("receipt",receipt(row));
            if(!matchesReceipt(row,filter)||!matchesNotice(row,filter.notice()))continue;
            var exceptions=new TreeSet<String>();
            for(Object metric:(Collection<?>)row.get("obligationMetrics")) {
                String problem=PROBLEMS.get(metric);
                if(problem!=null)exceptions.add(problem);
            }
            if(row.yes("changeReview")&&row.is("delivery","FAILED"))exceptions.add("REVIEW");
            // A disposal ticket targets one delivery. An employee objection can cover a shared inbox.
            var tickets=new ArrayList<Long>();
            for(Row issue:byMember.getOrDefault(row.n("memberId"),List.of())) {
                if(specificIssue&&!issue.is("type",filter.exception()))continue;
                if(issue.get("deliveryId")!=null) {
                    if(issue.n("deliveryId")!=row.id())continue;
                } else if(issue.get("inboxId")!=null&&issue.n("inboxId")!=row.n("inboxId"))continue;
                tickets.add(issue.id());
                exceptions.add("UNRESOLVED");
                exceptions.add(issue.s("type"));
            }
            if(!matchesException(exceptions,filter.exception()))continue;
            matchedIssues.addAll(tickets);
            selected.add(row.with("exceptions",exceptions,"openIssues",tickets.size()));
        }
        Row metrics=selected.size()==scope.size()?scoped:BatchStats.details(selected,at);
        return new Report(selected,metrics,totals,options,filter.filtered()?matchedIssues.size():issues.size());
    }
}
