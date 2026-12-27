package cn.xulan.workspace;

import cn.xulan.core.*;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

@Service
public class NoticeOutbox {
    private final Db db;
    public NoticeOutbox(Db db){this.db=db;}

    @Async("noticeExecutor")
    @TransactionalEventListener(fallbackExecution=true)
    public void queued(Actions.NoticeQueued event){deliver(event.tenant(),event.id());}

    // A durable site message becomes visible only after publication. A failed publication never undoes a grant.
    public void deliver(long t,long id) {
        try {
            db.update("""
                UPDATE notice n JOIN member m ON m.tenant_id=n.tenant_id AND m.id=n.member_id
                SET n.attempts=n.attempts+1,n.last_attempt_at=?,
                 n.status=IF(m.employed=1 AND m.status='ACTIVE','SENT','FAILED'),
                 n.sent_at=IF(m.employed=1 AND m.status='ACTIVE',?,NULL),n.next_attempt_at=NULL
                WHERE n.tenant_id=? AND n.id=? AND (n.status='PENDING' OR
                    (n.status='FAILED' AND n.next_attempt_at<=?))
                """,db.now(),db.now(),t,id,db.now());
        } catch(org.springframework.dao.DataAccessException failure) {
            // Delivery and recall have operator-controlled retry with grant checks.
            // Other site messages retry on the same row, with a bounded backoff.
            db.update("""
                UPDATE notice SET next_attempt_at=IF(attempts<5 AND unique_key NOT LIKE 'delivery:%'
                    AND unique_key NOT LIKE 'recall:%',TIMESTAMPADD(SECOND,1 << attempts,?),NULL),
                    status='FAILED',attempts=attempts+1,last_attempt_at=?
                WHERE tenant_id=? AND id=? AND (status='PENDING' OR
                    (status='FAILED' AND next_attempt_at<=?))
                """,db.now(),db.now(),t,id,db.now());
        }
    }
    public void recover() {
        for(Row r:db.all("""
             SELECT tenant_id,id FROM notice WHERE status='PENDING' OR (status='FAILED' AND next_attempt_at<=?)
             ORDER BY id LIMIT 250
             """,db.now()))
            deliver(r.n("tenantId"),r.id());
    }
}
