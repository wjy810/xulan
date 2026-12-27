package cn.xulan.core;

import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Coalesce wakeups across JVMs. A lease only reduces duplicate effort. If a JVM stalls,
 * row locks, state checks and unique keys still protect every business transition.
 * Use the database's UTC clock for ownership, independent of business time.
 */
@Component
public class WorkLeases {
    private final Db db;
    public WorkLeases(Db db){this.db=db;}

    public Lease acquire(long tenant,String task,long id) {
        String holder=UUID.randomUUID().toString();
        db.update("""
            INSERT INTO work_lease(tenant_id,task_key,object_id,holder,expires_at)
            VALUES(?,?,?,?,UTC_TIMESTAMP(3)+INTERVAL 30 SECOND)
            ON DUPLICATE KEY UPDATE holder=IF(expires_at<=UTC_TIMESTAMP(3),?,holder),
              expires_at=IF(holder=?,UTC_TIMESTAMP(3)+INTERVAL 30 SECOND,expires_at)
            """,tenant,task,id,holder,holder,holder);
        if(db.count("""
            SELECT COUNT(*) FROM work_lease WHERE tenant_id=? AND task_key=? AND object_id=? AND holder=?
              AND expires_at>UTC_TIMESTAMP(3)
            """,tenant,task,id,holder)==0)return null;
        return new Lease(tenant,task,id,holder);
    }

    public void maintenance(String task,Runnable work) {
        try(var lease=acquire(0,task,0)) {
            if(lease!=null)work.run();
        }
    }

    public final class Lease implements AutoCloseable {
        private final long tenant;
        private final String task;
        private final long id;
        private final String holder;
        private long renewed=System.nanoTime();
        private Lease(long tenant,String task,long id,String holder) {
            this.tenant=tenant;this.task=task;this.id=id;this.holder=holder;
        }
        public boolean current() {
            if(System.nanoTime()-renewed<Duration.ofSeconds(8).toNanos())return true;
            int count=db.update("""
                UPDATE work_lease SET expires_at=UTC_TIMESTAMP(3)+INTERVAL 30 SECOND
                WHERE tenant_id=? AND task_key=? AND object_id=? AND holder=? AND expires_at>UTC_TIMESTAMP(3)
                """,tenant,task,id,holder);
            if(count==1)renewed=System.nanoTime();
            return count==1;
        }
        @Override public void close() {
            db.update("DELETE FROM work_lease WHERE tenant_id=? AND task_key=? AND object_id=? AND holder=?",
                tenant,task,id,holder);
        }
    }
}
