package cn.xulan.ops;

import cn.xulan.core.Db;
import cn.xulan.core.Row;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Q05, Q08, Q10. No database or monitoring libraries are needed for the sampling lifecycle. */
class BacklogSamplerTest {
    @Test void failuresNeverPublishAFalseZeroAndTheNextSampleRecovers() {
        var db = mock(Db.class);
        var sampler = new BacklogSampler(db);
        var t = Instant.parse("2026-05-04T12:00:00Z");
        when(db.now()).thenReturn(t, t.plusSeconds(60), t.plusSeconds(120), t.plusSeconds(180));
        var data = Row.of(
            "noticePending", 1000L, "noticeFailed", 2L, "noticeRetryOverdue", 1L, "deliveryFailed", 20L,
            "previewStalled", 7L, "dispatchOverdue", 4L, "dispatchStalled", 9L, "expiryOverdue", 2L);
        when(db.one(anyString(), any(Object[].class)))
            .thenThrow(new IllegalStateException()).thenReturn(data, Row.of("noticePending", 0L),
                data.only(data.keySet().toArray(String[]::new)).with("noticePending", 0L));

        sampler.run();
        assertThat(sampler.timestamp()).isZero();
        assertThat(sampler.count("noticePending")).isNaN();

        sampler.run();
        var now = t.plusSeconds(60);
        var cutoff = now.minusSeconds(300);
        verify(db).one(anyString(), eq(cutoff), eq(now), eq(cutoff), eq(cutoff), eq(cutoff), eq(cutoff), eq(cutoff));
        assertThat(sampler.count("noticePending")).isEqualTo(1000);
        assertThat(sampler.count("deliveryFailed")).isEqualTo(20);

        sampler.run();
        assertThat(sampler.errors.sum()).isEqualTo(2);
        assertThat(sampler.timestamp()).isEqualTo(now.getEpochSecond());
        assertThat(sampler.count("noticePending")).isEqualTo(1000);

        sampler.run();
        assertThat(sampler.timestamp()).isEqualTo(t.plusSeconds(180).getEpochSecond());
        assertThat(sampler.count("noticePending")).isZero();
        assertThat(sampler.errors.sum()).isEqualTo(2);
    }
}
