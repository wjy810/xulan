package cn.xulan.ops;

import cn.xulan.core.Db;
import cn.xulan.core.Row;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** One bounded, read-only database snapshot. No business records leave the database. */
@Component
@Profile("deployment")
final class BacklogSampler implements Runnable {
    static final Map<String, String> QUEUES = Map.of(
        "notice_pending", "noticePending", "notice_failed", "noticeFailed",
        "notice_retry_overdue", "noticeRetryOverdue", "delivery_failed", "deliveryFailed",
        "preview_stalled", "previewStalled", "dispatch_overdue", "dispatchOverdue",
        "dispatch_stalled", "dispatchStalled", "expiry_overdue", "expiryOverdue");

    // LIMIT is inside each count. Only indexed work states are considered, even on a large history.
    private static final String SQL = """
        SELECT /*+ MAX_EXECUTION_TIME(1000) */
          (SELECT COUNT(*) FROM (
            SELECT 1 FROM notice FORCE INDEX (ix_outbox) WHERE status='PENDING' LIMIT 1000
          ) p) notice_pending,
          (SELECT COUNT(*) FROM (
            SELECT 1 FROM notice FORCE INDEX (ix_outbox) WHERE status='FAILED' LIMIT 1000
          ) f) notice_failed,
          (SELECT COUNT(*) FROM (
            SELECT 1 FROM notice FORCE INDEX (ix_retry_notice)
            WHERE status='FAILED' AND next_attempt_at<=? LIMIT 1000
          ) n) notice_retry_overdue,
          (SELECT COUNT(*) FROM (
            SELECT 1 FROM delivery FORCE INDEX (ix_delivery_work) WHERE status='FAILED' LIMIT 1000
          ) d) delivery_failed,
          (SELECT COUNT(*) FROM (
            SELECT 1 FROM preview_job FORCE INDEX (ix_preview_recovery)
            WHERE status IN ('QUEUED','RUNNING') AND (retry_after IS NULL OR retry_after<=?)
              AND created_at<=? LIMIT 1000
          ) j) preview_stalled,
          (SELECT COUNT(*) FROM (
            SELECT 1 FROM distribution_batch FORCE INDEX (ix_schedule)
            WHERE status='SCHEDULED' AND followup='OPEN'
              AND (starts_at<=? OR (starts_at IS NULL AND updated_at<=?)) LIMIT 1000
          ) b) dispatch_overdue,
          (SELECT COUNT(*) FROM (
            SELECT 1 FROM distribution_batch b FORCE INDEX (ix_schedule)
            WHERE b.status='RUNNING' AND b.followup='OPEN' AND b.updated_at<=?
              AND NOT EXISTS (SELECT 1 FROM work_lease l WHERE l.tenant_id=b.tenant_id AND l.task_key='dispatch'
                AND l.object_id=b.id AND l.expires_at>UTC_TIMESTAMP(3)) LIMIT 1000
          ) r) dispatch_stalled,
          (SELECT COUNT(*) FROM (
            SELECT 1 FROM access_grant FORCE INDEX (ix_expiry)
            WHERE status='ACTIVE' AND ends_at<=? LIMIT 1000
          ) g) expiry_overdue
        """;

    private record Snapshot(Row counts, long timestamp) {}
    private final Db db;
    private volatile Snapshot snapshot = new Snapshot(null, 0);
    final LongAdder errors = new LongAdder();

    BacklogSampler(Db db) { this.db = db; }

    @Override public void run() {
        try {
            var now = db.now();
            var late = now.minus(Duration.ofMinutes(5));
            Row counts = db.one(SQL, late, now, late, late, late, late, late);
            for (String column : QUEUES.values()) {
                if (!(counts.get(column) instanceof Number)) throw new IllegalStateException();
            }
            snapshot = new Snapshot(counts, now.getEpochSecond());
        } catch (RuntimeException failure) {
            // A failed sample must not clear the backlog, advance freshness or stop future polling.
            errors.increment();
            LoggerFactory.getLogger(BacklogSampler.class).warn("Backlog sample failed, retaining previous snapshot");
        }
    }

    double count(String column) {
        Row counts = snapshot.counts();
        return counts == null ? Double.NaN : counts.n(column);
    }

    long timestamp() { return snapshot.timestamp(); }
}
