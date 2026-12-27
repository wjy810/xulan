package cn.xulan.core;

import java.time.Instant;
import java.util.*;

public class Row extends LinkedHashMap<String,Object> {
    public static Row of(Object... pairs) { return new Row().with(pairs); }
    public static Row id(long id) { return of("id",id); }
    public Row with(Object... pairs) {
        if ((pairs.length & 1) != 0) throw new IllegalArgumentException("Key/value pairs expected");
        for (int i=0; i<pairs.length; i+=2) put((String)pairs[i], pairs[i+1]);
        return this;
    }
    public Row only(String... keys) {
        Row output = new Row();
        for (String key:keys) output.put(key,get(key));
        return output;
    }
    public Row without(String... keys) {
        for (String key:keys) remove(key);
        return this;
    }
    public String s(String key) { return Objects.toString(get(key), ""); }
    public Long nullable(String key) { return get(key)==null ? null : n(key); }
    public long n(String key) {
        Object value = get(key);
        if (value==null) return 0;
        return value instanceof Number number ? number.longValue() : Long.parseLong(value.toString());
    }
    public long id() { return n("id"); }
    public boolean yes(String key) {
        Object value = get(key);
        return value instanceof Boolean b ? b : "1".equals(s(key)) || "true".equals(s(key));
    }
    public Instant instant(String key) {
        Object value = get(key);
        return value==null ? null : value instanceof Instant i ? i : Instant.parse(value.toString());
    }
    public boolean is(String key, String... values) {
        return Arrays.asList(values).contains(s(key));
    }
    public static Row page(List<?> rows,int page,int size) {
        int p=Math.max(1,Math.min(page,1000000)), s=Math.min(100,Math.max(size,1));
        int start=Math.min((p-1)*s,rows.size());
        return of("items",rows.subList(start,Math.min(start+s,rows.size())),"total",rows.size(),"page",p,"size",s);
    }
}
