package cn.xulan;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class DeploymentGuardTest {
    @TempDir Path store;

    private MockEnvironment config() {
        return new MockEnvironment()
            .withProperty("app.store",store.toString()).withProperty("app.namespace","acceptance")
            .withProperty("app.demo","false").withProperty("app.secure-cookie","true")
            .withProperty("spring.datasource.username","company_app")
            .withProperty("spring.datasource.password",UUID.randomUUID().toString())
            .withProperty("spring.datasource.url","jdbc:mysql://db.example.invalid/assets?sslMode=VERIFY_IDENTITY")
            .withProperty("spring.data.redis.host","cache.example.invalid")
            .withProperty("spring.data.redis.ssl.enabled","true")
            .withProperty("spring.data.redis.password",UUID.randomUUID().toString())
            .withProperty("management.server.address","127.0.0.1")
            .withProperty("management.server.port","9791")
            .withProperty("server.address","127.0.0.1").withProperty("server.port","8781");
    }

    @Test void rejectsUnsafeProductionDefaultsBeforeFlyway() {
        Map.ofEntries(
            Map.entry("app.demo","true"),Map.entry("app.demo-password",UUID.randomUUID().toString()),
            Map.entry("app.secure-cookie","false"),Map.entry("app.namespace","xulan-local"),
            Map.entry("app.store","relative"),Map.entry("spring.datasource.username","root"),
            Map.entry("spring.datasource.password",""),Map.entry("spring.data.redis.password",""),
            Map.entry("spring.data.redis.ssl.enabled","false"),Map.entry("management.server.address","0.0.0.0"),
            Map.entry("management.server.port","8781"),Map.entry("server.address","0.0.0.0"),
            Map.entry("app.bootstrap-code","BOOT"),Map.entry("app.bootstrap-password","change-me")
        ).forEach((k,v)->assertThrows(IllegalStateException.class,()->DeploymentGuard.validate(config().withProperty(k,v)),k));
    }

    @Test void restrictsJdbcAndDoesNotEchoSecrets() {
        for(String url:new String[]{"jdbc:mysql://db.example.invalid/app?sslMode=PREFERRED",
                "jdbc:mysql://other/app?user=admin&password=privateMarker&sslMode=VERIFY_IDENTITY",
                "jdbc:mysql://db.example.invalid/app?sslMode=VERIFY_IDENTITY&sslMode=DISABLED",
                "jdbc:mysql://db.example.invalid/app?sslMode=VERIFY_IDENTITY&allowMultiQueries=true",
                "jdbc:mysql://db.example.invalid/app?sslMode=VERIFY_IDENTITY&allowPublicKeyRetrieval=true",
                "jdbc:mysql://127.0.0.1.evil.invalid/app","jdbc:mysql://bad host/?privateMarker"}){
            var ex=assertThrows(IllegalStateException.class,()->DeploymentGuard.validate(config().withProperty("spring.datasource.url",url)));
            assertFalse(ex.getMessage().contains("privateMarker"));
        }
    }

    @Test void acceptsPrivateProxyOrNativeTlsAndIsolatedDatabase() {
        DeploymentGuard.validate(config());
        DeploymentGuard.validate(config().withProperty("server.address","0.0.0.0").withProperty("server.ssl.enabled","true")
            .withProperty("spring.datasource.url","jdbc:mysql://127.0.0.1:3306/isolated?sslMode=REQUIRED")
            .withProperty("spring.data.redis.host","127.0.0.1").withProperty("spring.data.redis.ssl.enabled","false")
            .withProperty("app.bootstrap-code","TENANT-A").withProperty("app.bootstrap-name","测试企业")
            .withProperty("app.bootstrap-password","Q6"+UUID.randomUUID()));
    }
}
