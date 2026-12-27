package cn.xulan.ops;

import cn.xulan.core.Db;
import cn.xulan.core.Row;
import cn.xulan.core.WorkLeases;
import cn.xulan.delivery.Dispatch;
import cn.xulan.delivery.PreviewJobs;
import cn.xulan.org.CatalogCache;
import cn.xulan.storage.Vault;
import cn.xulan.workspace.Deadlines;
import cn.xulan.workspace.NoticeOutbox;
import cn.xulan.workspace.Recovery;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.ClassUtils;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Q05, BT-12/13. Exercise the release registry without starting a server, database or worker. */
class OperationsExportTest {
    private static final String PROMETHEUS = "io.micrometer.prometheusmetrics.";

    static boolean release() {
        return ClassUtils.isPresent(PROMETHEUS + "PrometheusMeterRegistry", OperationsExportTest.class.getClassLoader());
    }

    private AnnotationConfigApplicationContext context(Db db, StringRedisTemplate redis, Dispatch dispatch) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("deployment");
        context.registerBean(Db.class, () -> db);
        context.registerBean(StringRedisTemplate.class, () -> redis);
        context.registerBean(Dispatch.class, () -> dispatch);
        context.registerBean(Deadlines.class, () -> mock(Deadlines.class));
        context.registerBean(NoticeOutbox.class, () -> mock(NoticeOutbox.class));
        context.registerBean(Vault.class, () -> mock(Vault.class));
        context.registerBean(WorkLeases.class, () -> mock(WorkLeases.class));
        context.registerBean(PreviewJobs.class, () -> mock(PreviewJobs.class));
        context.register(CatalogCache.class, Recovery.class);
        context.scan("cn.xulan.ops");
        return context;
    }

    @Test void noRegistryStillRunsRecoveryAndDoesNotSample() {
        var db = mock(Db.class);
        var dispatch = mock(Dispatch.class);
        try (var context = context(db, mock(StringRedisTemplate.class), dispatch)) {
            context.refresh();
            context.getBean(Recovery.class).dispatch();
            verify(dispatch).recover();
            verifyNoInteractions(db);
            var metrics = context.getBean(OperationsMetrics.class);
            var timing = metrics.timings.get(OperationsMetrics.Task.DISPATCH);
            assertThat(timing.runs.sum()).isEqualTo(1);
            assertThat(timing.nanos.sum()).isPositive();
            assertThat(timing.errors.sum()).isZero();
        }
    }

    @Test void cacheMissIsHealthyAndMissingRedisStillFallsBackWithoutAMeterRegistry() {
        var db = mock(Db.class);
        when(db.all(contains("FROM dictionary"), eq(901L), eq("jobs"))).thenReturn(List.of(Row.id(5)));
        var metrics = new OperationsMetrics();
        var beans = new DefaultListableBeanFactory();
        var cache = new CatalogCache(db, beans.getBeanProvider(StringRedisTemplate.class), "local", metrics);
        assertThat(cache.list(901, "jobs", 1)).extracting(Row::id).containsExactly(5L);
        assertThat(metrics.degradations.get(OperationsMetrics.RedisOperation.READ).get()).isEqualTo(1);

        var redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
        beans.registerSingleton("redis", redis);
        when(redis.opsForValue().get(anyString())).thenReturn(null);
        assertThat(cache.list(901, "jobs", 1)).extracting(Row::id).containsExactly(5L);
        assertThat(metrics.degradations.get(OperationsMetrics.RedisOperation.READ).get()).isEqualTo(1);
        assertThat(metrics.degradations.get(OperationsMetrics.RedisOperation.WRITE).get()).isZero();
    }

    @Test @EnabledIf("release")
    void exportsOnlyFixedLabelsAndPreservesRecoveryErrorsAndCacheFallback() throws Exception {
        var config = Class.forName(PROMETHEUS + "PrometheusConfig");
        var registry = Class.forName(PROMETHEUS + "PrometheusMeterRegistry")
            .getConstructor(config).newInstance(config.getField("DEFAULT").get(null));
        var db = mock(Db.class);
        var redis = mock(StringRedisTemplate.class);
        var dispatch = mock(Dispatch.class);
        var failure = new IllegalStateException("privateMarker");
        doThrow(failure).when(dispatch).recover();
        when(redis.opsForValue()).thenThrow(failure);
        when(redis.delete(anyCollection())).thenThrow(failure);
        when(db.all(contains("FROM dictionary"), eq(901L), eq("devices"))).thenReturn(List.of(Row.id(1)));
        try (var context = context(db, redis, dispatch)) {
            context.getBeanFactory().registerSingleton("prometheusMeterRegistry", registry);
            context.refresh();
            var cache = context.getBean(CatalogCache.class);
            assertThat(cache.list(901, "devices", 33)).hasSize(1);
            cache.bumpAndEvictAfterCommit(901, "devices");

            var recovery = context.getBean(Recovery.class);
            assertThatThrownBy(recovery::dispatch).isSameAs(failure);
            recovery.previews();
            recovery.deliver();
            recovery.deadlines();
            recovery.cleanup();

            clearInvocations(db);
            for (int i = 0; i < 2; i++) {
                String scrape = (String) registry.getClass().getMethod("scrape").invoke(registry);
                assertThat(scrape).doesNotContain("privateMarker", "devices", "asset:", "tenant=", "member=");
                for (String operation : List.of("read", "write", "evict"))
                    assertThat(scrape).contains("xulan_redis_degradations_total{operation=\"" + operation + "\"} 1");
                for (String task : List.of("dispatch", "preview", "notices", "deadlines", "cleanup")) {
                    String label = "{task=\"" + task + "\"} ";
                    assertThat(scrape).contains("xulan_scheduler_seconds_count" + label + "1",
                        "xulan_scheduler_seconds_sum" + label,
                        "xulan_scheduler_errors_total" + label + (task.equals("dispatch") ? "1" : "0"));
                }
                assertThat(scrape).contains("xulan_backlog{queue=\"preview_stalled\"} NaN",
                    "xulan_backlog_last_success_timestamp_seconds 0", "xulan_backlog_errors_total 0");
            }
            verifyNoInteractions(db);
            var sample = context.getBean(BacklogSampler.class);
            var now = Instant.ofEpochSecond(1_800_000_000);
            when(db.now()).thenReturn(now, now.plusSeconds(60));
            when(db.one(anyString(), any(Object[].class))).thenReturn(Row.of(
                "noticePending", 2L, "noticeFailed", 3L, "noticeRetryOverdue", 4L, "deliveryFailed", 5L,
                "previewStalled", 6L, "dispatchOverdue", 7L, "dispatchStalled", 8L, "expiryOverdue", 9L))
                .thenThrow(failure);
            sample.run();
            sample.run();
            String scrape = (String) registry.getClass().getMethod("scrape").invoke(registry);
            assertThat(scrape).contains("xulan_backlog{queue=\"notice_pending\"} 2",
                "xulan_backlog{queue=\"notice_failed\"} 3", "xulan_backlog{queue=\"notice_retry_overdue\"} 4",
                "xulan_backlog{queue=\"delivery_failed\"} 5", "xulan_backlog{queue=\"preview_stalled\"} 6",
                "xulan_backlog{queue=\"dispatch_overdue\"} 7", "xulan_backlog{queue=\"dispatch_stalled\"} 8",
                "xulan_backlog{queue=\"expiry_overdue\"} 9", "xulan_backlog_errors_total 1");
            double timestamp = scrape.lines().filter(s -> s.startsWith("xulan_backlog_last_success_timestamp_seconds "))
                .mapToDouble(s -> Double.parseDouble(s.split(" ")[1])).findFirst().orElseThrow();
            assertThat(timestamp).isEqualTo(1_800_000_000);
        } finally {
            registry.getClass().getMethod("close").invoke(registry);
        }
    }
}
