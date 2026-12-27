package cn.xulan.delivery;

import java.time.Instant;
import java.util.*;
import static cn.xulan.core.Failure.*;

public record Rules(
    String title, Long policyId, long revisionId, List<Long> deviceIds,
    List<Long> departmentIds, boolean includeChildren,List<Long> memberIds, List<Long> excludeIds,
    List<Long> jobIds, List<Long> regionIds, boolean required, boolean allowDownload,
    boolean partial,int hours, Instant startsAt, Instant endsAt, long responsibleId, Long version,
    Long relatedId, boolean repeat, String repeatReason
) {
    public Rules {
        title=cn.xulan.core.Failure.required(title,140,"批次标题");
        deviceIds=validIds(deviceIds);
        departmentIds=validIds(departmentIds);
        memberIds=validIds(memberIds);
        excludeIds=validIds(excludeIds);
        jobIds=validIds(jobIds);
        regionIds=validIds(regionIds);
        if(!required) hours=0;
        check(!required || hours>0 && hours<=8760,"签收期限需在 1 至 8760 小时之间");
        if(repeat) repeatReason=cn.xulan.core.Failure.required(repeatReason,500,"重新签收原因");
    }
    static List<Long> validIds(List<Long> ids) {
        if(ids==null) return List.of();
        check(ids.size()<=5000 && ids.stream().allMatch(n->n!=null&&n>0),"范围编号无效");
        return ids.stream().distinct().sorted().toList();
    }
    public boolean matches(long job,long region) {
        return (jobIds.isEmpty() || jobIds.contains(job)) && (regionIds.isEmpty() || regionIds.contains(region));
    }
}
