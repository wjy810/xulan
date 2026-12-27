package cn.xulan.org;

import cn.xulan.core.Db;
import cn.xulan.core.Row;
import cn.xulan.ops.OperationsMetrics;
import cn.xulan.ops.OperationsMetrics.RedisOperation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 可重建字典的 Redis 缓存，按环境命名空间、企业与 catalog_version 隔离。
 * 绝不用于授权判定；Redis 不可用时无缝降级回源 MySQL。
 */
@Service
public class CatalogCache {
    public static final Set<String> KINDS =
            Set.of("departments", "jobs", "regions", "devices", "products", "languages", "categories");
    private static final Logger LOG = LoggerFactory.getLogger(CatalogCache.class);
    private static final Duration TTL = Duration.ofMinutes(10);

    private final Db db;
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final String namespace;
    private final OperationsMetrics metrics;

    public CatalogCache(Db db, ObjectProvider<StringRedisTemplate> redisProvider, String namespace) {
        this(db, redisProvider, namespace, new OperationsMetrics());
    }

    @Autowired
    public CatalogCache(
            Db db,
            ObjectProvider<StringRedisTemplate> redisProvider,
            @Value("${app.namespace:xulan-local}") String namespace,
            OperationsMetrics metrics) {
        this.db = db;
        this.redisProvider = redisProvider;
        this.metrics = metrics;
        this.namespace = namespace == null || namespace.isBlank() ? "xulan-local" : namespace.strip();
    }

    public String key(long tenantId, String kind, long catalogVersion) {
        return "asset:" + namespace + ":" + tenantId + ":dict:" + kind + ":v" + catalogVersion;
    }

    public long catalogVersion(long tenantId) {
        return db.count("SELECT catalog_version FROM tenant WHERE id=?", tenantId);
    }

    public List<Row> list(long tenantId, String kind) {
        long version = catalogVersion(tenantId);
        return list(tenantId, kind, version);
    }

    public List<Row> list(long tenantId, String kind, long catalogVersion) {
        String cacheKey = key(tenantId, kind, catalogVersion);
        StringRedisTemplate redis = null;
        try {
            redis = redisProvider.getIfAvailable();
            if (redis == null) {
                degraded(RedisOperation.READ);
            } else {
                String cached = redis.opsForValue().get(cacheKey);
                if (cached != null) {
                    return normalizeOptions(db.rows(cached));
                }
            }
        } catch (Exception ex) {
            degraded(RedisOperation.READ);
        }

        List<Row> fresh = loadFromDb(tenantId, kind);
        if (redis != null) {
            try {
                redis.opsForValue().set(cacheKey, db.json(fresh), TTL);
            } catch (Exception ex) {
                degraded(RedisOperation.WRITE);
            }
        }
        return fresh;
    }

    /**
     * 递增企业目录版本并在数据库事务提交后清理上一版本缓存键。
     */
    public long bumpAndEvictAfterCommit(long tenantId, String... kinds) {
        long previousVersion = catalogVersion(tenantId);
        db.update("UPDATE tenant SET catalog_version=catalog_version+1 WHERE id=?", tenantId);
        List<String> keysToDelete = new ArrayList<>();
        for (String kind : kinds.length == 0 ? KINDS.toArray(String[]::new) : kinds) {
            keysToDelete.add(key(tenantId, kind, previousVersion));
        }
        Runnable evict = () -> evictKeys(keysToDelete);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            evict.run();
                        }
                    });
        } else {
            evict.run();
        }
        return previousVersion + 1;
    }

    private void evictKeys(List<String> keys) {
        if (keys.isEmpty()) return;
        try {
            StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis == null) degraded(RedisOperation.EVICT);
            else redis.delete(keys);
        } catch (Exception ex) {
            degraded(RedisOperation.EVICT);
        }
    }

    private void degraded(RedisOperation operation) {
        long count = metrics.degraded(operation);
        if (count == 1 || count % 100 == 0) {
            LOG.warn("Redis dictionary operation {} degraded (count={})", operation, count);
        }
    }

    private List<Row> loadFromDb(long tenantId, String kind) {
        List<Row> rows =
                db.all(
                        "SELECT id,code,name,parent_id,active FROM dictionary WHERE tenant_id=? AND kind=? ORDER BY id ASC",
                        tenantId,
                        kind);
        return normalizeOptions(rows);
    }

    private static List<Row> normalizeOptions(List<Row> raw) {
        List<Row> result = new ArrayList<>(raw.size());
        for (Row row : raw) {
            Long parent = row.nullable("parentId");
            if (parent != null && parent == 0L) {
                parent = null;
            }
            result.add(
                    Row.of(
                            "id", row.id(),
                            "code", row.s("code"),
                            "name", row.s("name"),
                            "parentId", parent,
                            "active", row.yes("active")));
        }
        return result;
    }
}
