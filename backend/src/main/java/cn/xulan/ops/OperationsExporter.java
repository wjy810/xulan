package cn.xulan.ops;

import cn.xulan.ops.OperationsMetrics.Timing;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.ToDoubleFunction;
import java.util.function.ToLongFunction;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** micrometer-core is only on the release classpath. Resolve its public API once, outside business calls. */
@Component
@Profile("deployment")
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
final class OperationsExporter implements SmartInitializingSingleton {
    private final ListableBeanFactory beans;
    private final OperationsMetrics metrics;
    private final BacklogSampler backlog;
    private ScheduledExecutorService sampler;

    OperationsExporter(ListableBeanFactory beans, OperationsMetrics metrics, BacklogSampler backlog) {
        this.beans = beans;
        this.metrics = metrics;
        this.backlog = backlog;
    }

    @Override public void afterSingletonsInstantiated() {
        try {
            Class<?> type = Class.forName("io.micrometer.core.instrument.MeterRegistry");
            Object registry = beans.getBeanProvider(type).getIfAvailable();
            if (registry == null) return;
            var tags = Class.forName("io.micrometer.core.instrument.Tags").getMethod("of", String.class, String.class);
            var gauge = type.getMethod("gauge", String.class, Iterable.class, Object.class, ToDoubleFunction.class);
            Object more = type.getMethod("more").invoke(registry);
            var counter = more.getClass().getMethod("counter", String.class, Iterable.class, Number.class);
            var timer = more.getClass().getMethod("timer", String.class, Iterable.class, Object.class,
                ToLongFunction.class, ToDoubleFunction.class, TimeUnit.class);

            for (var entry : metrics.degradations.entrySet()) {
                var labels = tags.invoke(null, "operation", entry.getKey().name().toLowerCase(Locale.ROOT));
                counter.invoke(more, "xulan.redis.degradations", labels, entry.getValue());
            }
            for (var entry : metrics.timings.entrySet()) {
                var labels = tags.invoke(null, "task", entry.getKey().name().toLowerCase(Locale.ROOT));
                counter.invoke(more, "xulan.scheduler.errors", labels, entry.getValue().errors);
                timer.invoke(more, "xulan.scheduler", labels, entry.getValue(),
                    (ToLongFunction<Timing>) t -> t.runs.sum(), (ToDoubleFunction<Timing>) t -> t.nanos.sum(),
                    TimeUnit.NANOSECONDS);
            }
            for (var queue : BacklogSampler.QUEUES.entrySet()) {
                var labels = tags.invoke(null, "queue", queue.getKey());
                gauge.invoke(registry, "xulan.backlog", labels, backlog,
                    (ToDoubleFunction<BacklogSampler>) b -> b.count(queue.getValue()));
            }
            gauge.invoke(registry, "xulan.backlog.last.success.timestamp.seconds", List.of(), backlog,
                (ToDoubleFunction<BacklogSampler>) BacklogSampler::timestamp);
            counter.invoke(more, "xulan.backlog.errors", List.of(), backlog.errors);
            sampler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("xulan-backlog").factory());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            LoggerFactory.getLogger(OperationsExporter.class).warn("Operations metrics registration failed");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (sampler != null) sampler.scheduleWithFixedDelay(backlog, 10, 60, TimeUnit.SECONDS);
    }

    @PreDestroy void stop() {
        if (sampler != null) sampler.shutdownNow();
    }
}
