package cn.xulan.core;

import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.xulan.core.Failure.*;

@Component
public class Actions {
    public static final String EVENT_COLUMNS="id,actor,action,object_type,object_id,detail,reason,request_id,created_at";
    private final Db db;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher publisher;
    public record NoticeQueued(long tenant,long id) {}
    public interface ResultAuthority {
        void require(Actor actor,String operation,Row result,List<Long> subjectIds);
    }
    private final ResultAuthority authority;

    public Actions(Db db, TransactionTemplate tx,ApplicationEventPublisher publisher,ResultAuthority authority) {
        this.authority=authority;
        this.db=db;
        this.tx=tx;
        this.publisher=publisher;
    }
    public Row result(Actor a,String key) {
        var matches=db.all("""
            SELECT operation,response,subject_ids FROM command_log WHERE tenant_id=? AND actor_id=? AND request_id=?
            AND response IS NOT NULL LIMIT 2
            """,a.tenant(),a.id(),key);
        if(matches.isEmpty())throw missing();
        if(matches.size()!=1)throw conflict("AMBIGUOUS_REQUEST","该编号用于多项操作，请按原业务页面核对");
        Row entry=matches.getFirst();
        return Row.of("operation",entry.s("operation"),"result",replay(a,entry.s("operation"),entry));
    }

    private Row replay(Actor a,String operation,Row entry) {
        Row result=db.parse(entry.s("response"),Row.class);
        authority.require(a,operation,result,entry.get("subjectIds")==null?List.of():db.ids(entry.s("subjectIds")));
        return result;
    }

    public String inputHash(Actor a,Object input) {
        check(a.request()!=null && a.request().matches("[A-Za-z0-9:_.-]{8,80}"),"缺少有效的请求编号，请刷新重试");
        return Db.digest(db.json(input));
    }
    public static void sameInput(String saved,String hash) {
        if (!saved.equals(hash))throw conflict("IDEMPOTENCY_CONFLICT","相同请求编号不可提交不同的内容");
    }
    // Optimistic lookup before reserving space. run() still serializes the final commit.
    public Row completed(Actor a,String op,String hash) {
        Row record=db.find("""
            SELECT content_hash,response,subject_ids FROM command_log
            WHERE tenant_id=? AND actor_id=? AND operation=? AND request_id=?
            """,a.tenant(),a.id(),op,a.request());
        if(record==null)return null;
        sameInput(record.s("contentHash"),hash);
        return record.get("response")==null?null:replay(a,op,record);
    }
    // The command and the result commit together. A retry waits on the same unique key.
    public Row run(Actor a,String op,Object input,Supplier<Row> body) {
        return run(a,op,input,List.of(),body);
    }
    public Row run(Actor a,String op,Object input,List<Long> subjectIds,Supplier<Row> body) {
        String hash=inputHash(a,input);
        return tx.execute(status->{
            db.update("""
                INSERT INTO command_log(tenant_id,actor_id,operation,request_id,content_hash,created_at)
                VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE operation=operation
                """,a.tenant(),a.id(),op,a.request(),hash,db.now());
            Row record=db.one("""
                SELECT content_hash,response,subject_ids FROM command_log
                WHERE tenant_id=? AND actor_id=? AND operation=? AND request_id=? FOR UPDATE
                """,a.tenant(),a.id(),op,a.request());
            sameInput(record.s("contentHash"),hash);
            if(record.get("response")!=null) return replay(a,op,record);
            Row result=body.get();
            // Never preserve a cleartext activation credential in a replayable command.
            Row safe=result.containsKey("token")?Row.id(result.id()).with("issued",true):result;
            db.update("UPDATE command_log SET response=?,subject_ids=? WHERE tenant_id=? AND actor_id=? AND operation=? AND request_id=?",
                db.json(safe),subjectIds.isEmpty()?null:db.json(subjectIds),a.tenant(),a.id(),op,a.request());
            return result;
        });
    }

    public void log(Actor a,String type,long id,String action,String detail,String reason) {
        db.update("""
            INSERT INTO audit_event(tenant_id,actor_id,actor,action,object_type,object_id,detail,reason,request_id,created_at)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,a.tenant(),a.id(),a.name(),action,type,id,limited(detail,1500,"事件摘要"),limited(reason,500,"原因"),a.request(),db.now());
    }
    public Row record(Actor a,String type,long id,String action,String detail) {
        log(a,type,id,action,detail,null);
        return Row.id(id);
    }
    public List<Row> events(Actor a,String type,long id) {
        return db.all("SELECT "+EVENT_COLUMNS+" FROM audit_event WHERE tenant_id=? AND object_type=? AND object_id=? ORDER BY id DESC LIMIT 150",
            a.tenant(),type,id);
    }
    public long notify(long tenant,long member,String title,String body,String path,String key) {
        db.update("""
            INSERT INTO notice(tenant_id,member_id,title,body,path,unique_key,created_at)
            VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE unique_key=unique_key
            """,tenant,member,title,body,path,key,db.now());
        long id=db.count("SELECT id FROM notice WHERE tenant_id=? AND member_id=? AND unique_key=?",tenant,member,key);
        publisher.publishEvent(new NoticeQueued(tenant,id));
        return id;
    }
    public void retryNotice(long tenant,long id) {
        changed(db.update("UPDATE notice SET status='PENDING',next_attempt_at=NULL WHERE tenant_id=? AND id=? AND status='FAILED'",tenant,id));
        publisher.publishEvent(new NoticeQueued(tenant,id));
    }
}
