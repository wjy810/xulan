package cn.xulan.ops;

import java.util.EnumMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.stereotype.Component;

/** The business path only updates local counters. The release exporter binds them once at startup. */
@Component
public final class OperationsMetrics {
    public enum Task { DISPATCH, PREVIEW, NOTICES, DEADLINES, CLEANUP }
    public enum RedisOperation { READ, WRITE, EVICT }

    static final class Timing {
        final LongAdder runs = new LongAdder();
        final LongAdder nanos = new LongAdder();
        final LongAdder errors = new LongAdder();
    }

    final EnumMap<Task, Timing> timings = new EnumMap<>(Task.class);
    final EnumMap<RedisOperation, AtomicLong> degradations = new EnumMap<>(RedisOperation.class);

    public OperationsMetrics() {
        for (Task task : Task.values()) timings.put(task, new Timing());
        for (RedisOperation op : RedisOperation.values()) degradations.put(op, new AtomicLong());
    }

    public long degraded(RedisOperation operation) {
        return degradations.get(operation).incrementAndGet();
    }

    public void run(Task task, Runnable work) {
        Timing timing = timings.get(task);
        long start = System.nanoTime();
        boolean completed = false;
        try {
            work.run();
            completed = true;
        } finally {
            timing.nanos.add(System.nanoTime() - start);
            timing.runs.increment();
            if (!completed) timing.errors.increment();
        }
    }
}
