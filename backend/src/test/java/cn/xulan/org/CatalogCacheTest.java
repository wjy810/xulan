package cn.xulan.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.xulan.core.Db;
import cn.xulan.core.Row;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;

class CatalogCacheTest {
    private Db db;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private ObjectProvider<StringRedisTemplate> provider;
    private CatalogCache cache;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        db = spy(new Db(mock(JdbcTemplate.class), new ObjectMapper(), Clock.systemUTC()));
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        cache = new CatalogCache(db, provider, "xulan-test");
    }

    @Test
    void keyIncludesNamespaceTenantKindAndCatalogVersion() {
        assertThat(cache.key(7L, "devices", 3L)).isEqualTo("asset:xulan-test:7:dict:devices:v3");
    }

    @Test
    void hitsRedisCacheWithoutQueryingDb() {
        List<Row> expected = List.of(Row.of("id", 1L, "code", "C200-A", "name", "C200 A 型", "parentId", null, "active", true));
        String serialized = db.json(expected);
        when(valueOps.get("asset:xulan-test:1:dict:devices:v2")).thenReturn(serialized);

        List<Row> result = cache.list(1L, "devices", 2L);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().s("code")).isEqualTo("C200-A");
        verify(db, never()).all(anyString(), any(Object[].class));
    }

    @Test
    void degradesGracefullyToMysqlWhenRedisThrows() {
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));
        doReturn(List.of(Row.of("id", 2L, "code", "C200-B", "name", "C200 B 型", "parentId", 0L, "active", true)))
                .when(db)
                .all(contains("FROM dictionary"), eq(1L), eq("devices"));

        List<Row> result = cache.list(1L, "devices", 4L);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().get("parentId")).isNull();
        assertThat(result.getFirst().s("code")).isEqualTo("C200-B");
    }

    @Test
    void writesBackWithTtlOnCacheMissAndEvictsOnBump() {
        when(valueOps.get("asset:xulan-test:1:dict:jobs:v1")).thenReturn(null);
        doReturn(List.of(Row.of("id", 10L, "code", "ENGINEER", "name", "售后工程师", "parentId", 0L, "active", true)))
                .when(db)
                .all(contains("FROM dictionary"), eq(1L), eq("jobs"));

        List<Row> list = cache.list(1L, "jobs", 1L);
        assertThat(list).hasSize(1);
        verify(valueOps).set(eq("asset:xulan-test:1:dict:jobs:v1"), anyString(), eq(Duration.ofMinutes(10)));

        doReturn(1L).when(db).count(contains("SELECT catalog_version"), eq(1L));
        doReturn(1).when(db).update(contains("UPDATE tenant SET catalog_version"), eq(1L));
        long next = cache.bumpAndEvictAfterCommit(1L, "jobs");
        assertThat(next).isEqualTo(2L);
        verify(redis).delete(List.of("asset:xulan-test:1:dict:jobs:v1"));
    }
}
