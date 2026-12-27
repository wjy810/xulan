package cn.xulan.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

@Component
public class Db {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public Db(JdbcTemplate jdbc,ObjectMapper json,Clock clock) {
        this.jdbc=jdbc;
        this.json=json;
        this.clock=clock;
    }
    public Instant now() { return clock.instant().truncatedTo(ChronoUnit.MILLIS); }
    public String json(Object object) {
        try { return json.writeValueAsString(object); }
        catch(JsonProcessingException e) { throw new IllegalStateException("JSON serialization failed",e); }
    }
    public <T> T parse(String value,Class<T> cls) {
        try { return json.readValue(value,cls); }
        catch(JsonProcessingException e) { throw new IllegalStateException("Invalid persisted JSON",e); }
    }
    private <T> T read(String value,TypeReference<T> kind) {
        try { return json.readValue(value,kind); }
        catch(JsonProcessingException e) { throw new IllegalStateException("Invalid persisted JSON",e); }
    }
    public List<Row> rows(String value) { return read(value,new TypeReference<>(){}); }
    public List<String> strings(String value) { return read(value,new TypeReference<>(){}); }
    public List<Long> ids(String value) { return read(value,new TypeReference<>(){}); }

    public static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static String camel(String s) {
        var result=new StringBuilder();
        boolean upper=false;
        for(char c:s.toCharArray()){
            if(c=='_'){upper=true;continue;}
            result.append(upper?Character.toUpperCase(c):c);
            upper=false;
        }
        return result.toString();
    }
    private static final RowMapper<Row> MAPPER=(rs,index)->{
        ResultSetMetaData meta=rs.getMetaData();
        var row=new Row();
        for(int i=1;i<=meta.getColumnCount();i++){
            Object value=rs.getObject(i);
            if(value instanceof LocalDateTime dt) value=dt.toInstant(ZoneOffset.UTC);
            if(value instanceof Timestamp t) value=t.toInstant();
            if(value instanceof byte[] bytes) value=new String(bytes,StandardCharsets.UTF_8);
            row.put(camel(meta.getColumnLabel(i)),value);
        }
        return row;
    };
    private static Object[] params(Object... args) {
        return Arrays.stream(args).map(o->o instanceof Instant t ? LocalDateTime.ofInstant(t,ZoneOffset.UTC) : o).toArray();
    }
    public List<Row> all(String sql,Object... args) { return jdbc.query(sql,MAPPER,params(args)); }
    public Row find(String sql,Object... args) {
        var list=all(sql,args);
        return list.isEmpty()? null:list.getFirst();
    }
    public Row one(String sql,Object... args) {
        Row row=find(sql,args);
        if(row==null) throw Failure.missing();
        return row;
    }
    public long count(String sql,Object... args) {
        Long value=jdbc.queryForObject(sql,Long.class,params(args));
        return value==null ? 0L : value;
    }
    public int update(String sql,Object... args) { return jdbc.update(sql,params(args)); }
    public long insert(String sql,Object... args) {
        var holder=new GeneratedKeyHolder();
        Object[] arguments=params(args);
        jdbc.update(c->{
            var ps=c.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);
            int i=0;
            for(Object v:arguments) ps.setObject(++i,v);
            return ps;
        },holder);
        return Objects.requireNonNull(holder.getKey()).longValue();
    }
    public Row page(String select,String from,String order,List<Object> args,int page,int size) {
        int p=Math.max(1,Math.min(page,1000000)),s=Math.min(100,Math.max(size,1));
        long total=count("SELECT count(*) "+from,args.toArray());
        var query=new ArrayList<>(args);
        query.add(s);
        query.add((p-1)*s);
        List<Row> list=all("SELECT "+select+" "+from+" ORDER BY "+order+" LIMIT ? OFFSET ?",query.toArray());
        return Row.of("items",list,"total",total,"page",p,"size",s);
    }

    /** A domain-owned, already scoped read. Callers can page it or project it into a union. */
    public record Selection(String fields,String from,List<Object> args) {
        public Selection { args=List.copyOf(args); }
        public String sql() { return "SELECT "+fields+" "+from; }
        public Row page(Db db,String order,int page,int size) {
            return db.page(fields,from,order,args,page,size);
        }
    }
    public static String marks(Collection<?> values) {
        return values.isEmpty() ? "(NULL)" : "("+String.join(",",Collections.nCopies(values.size(),"?"))+")";
    }
    public static String like(String text) {
        return "%"+text.strip().replace("\\","\\\\").replace("%","\\%").replace("_","\\_")+"%";
    }
}
