package cn.xulan.core;

import java.util.*;

public record Actor(long tenant, long id, String name, long department, Set<String> roles,
                    Map<String, Set<Long>> grants, String request, String csrf) {
    public boolean has(String action) { return grants.containsKey(action); }
    public boolean mayUpload() { return has("author")||has("translate")||has("upload"); }
    public boolean can(String action,long dept) {
        Set<Long> allowed=grants.getOrDefault(action,Set.of());
        return allowed.contains(0L) || allowed.contains(dept);
    }
    public void require(String action) { Failure.allow(has(action)); }
    public void require(String action,long dept) { Failure.allow(can(action,dept)); }
    public Set<Long> scope(String action) { return grants.getOrDefault(action,Set.of()); }
    public Actor forRequest(String requestId) {
        return new Actor(tenant,id,name,department,roles,grants,requestId,csrf);
    }
}
