package cn.xulan;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;

/** The deployable artifact opts in at build time. Changing an environment profile cannot remove the checks. */
public final class DeploymentGuard {
    private DeploymentGuard() {}
    public static boolean packaged() {
        return new ClassPathResource("application-deployment.yml").exists();
    }
    static void install(SpringApplication app) {
        if (!packaged()) return;
        app.setAdditionalProfiles("deployment");
        app.addInitializers(context -> {
            validate(context.getEnvironment());
            require(new ClassPathResource("static/index.html").exists(),"缺少前端构建产物");
        });
    }

    private static void require(boolean ok,String label) {
        if(!ok)throw new IllegalStateException("部署配置检查失败 · "+label);
    }
    private static boolean local(String host) {
        return Set.of("localhost","127.0.0.1","::1","[::1]").contains(host.toLowerCase(Locale.ROOT));
    }
    private static boolean secret(String value) {
        String lower=value.strip().toLowerCase(Locale.ROOT);
        return !lower.isBlank() && !lower.startsWith("<") && !lower.startsWith("${")
            && !Set.of("changeme","change-me","password","replace-me","example","123456","root").contains(lower);
    }

    static void validate(Environment e) {
        require(!e.getProperty("app.demo",Boolean.class,false)&&e.getProperty("app.demo-password","").isEmpty(),
            "请关闭 DEMO_ENABLED 并移除 DEMO_PASSWORD");
        require(e.getProperty("app.secure-cookie",Boolean.class,true),"必须启用 SECURE_COOKIE");
        require(local(e.getProperty("server.address",""))||e.getProperty("server.ssl.enabled",Boolean.class,false),
            "请绑定回环地址并使用 HTTPS 反代，或配置服务端 TLS");
        int management=e.getProperty("management.server.port",Integer.class,-1);
        require(management>0&&management<=65535&&management!=e.getProperty("server.port",Integer.class,8781)
            &&"127.0.0.1".equals(e.getProperty("management.server.address")),"监控必须监听独立的本机端口");
        String namespace=e.getProperty("app.namespace","");
        require(namespace.matches("[a-zA-Z0-9_-]{1,64}")&&!namespace.equalsIgnoreCase("xulan-local"),"请设置独立的 CACHE_NAMESPACE");
        require(Path.of(e.getProperty("app.store","")).isAbsolute(),"FILE_ROOT 必须是绝对路径");
        String dbUser=e.getProperty("spring.datasource.username","").strip();
        require(!dbUser.isBlank()&&!Set.of("root","xulan_test","xulan_dev").contains(dbUser.toLowerCase(Locale.ROOT))
            &&secret(e.getProperty("spring.datasource.password","")),"请使用专用的 MySQL 账号和密码");
        require(jdbc(e.getProperty("spring.datasource.url","")),"请核对 DB_URL。远程 MySQL 要求 sslMode=VERIFY_IDENTITY，禁止透传凭据、多语句及公钥自动获取");
        require(secret(e.getProperty("spring.data.redis.password","")),"请配置 REDIS_PASSWORD");
        require(e.getProperty("spring.data.redis.url","").isBlank() &&
            (local(e.getProperty("spring.data.redis.host",""))||e.getProperty("spring.data.redis.ssl.enabled",Boolean.class,false)),
            "请使用独立的 Redis 参数，远程 Redis 必须启用 TLS");
        String code=e.getProperty("app.bootstrap-code",""),name=e.getProperty("app.bootstrap-name",""),
            password=e.getProperty("app.bootstrap-password","");
        if(!code.isBlank()||!name.isBlank()||!password.isEmpty()) {
            require(code.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,39}")&&!name.isBlank()&&name.length()<=100,
                "请同时配置首次开通企业的代码、名称和管理员口令");
            require(secret(password)&&password.length()>=14 && password.getBytes(StandardCharsets.UTF_8).length<=72
                &&password.chars().anyMatch(Character::isDigit)&&password.chars().anyMatch(Character::isLetter)
                &&password.chars().distinct().count()>=8,"初始管理员口令应为包含字母和数字的随机值，至少 14 位，最多 72 字节");
        }
    }

    // Only one host. Do not include the URL, query parameters or their parsing exception in a startup log.
    private static boolean jdbc(String value) {
        if(!value.startsWith("jdbc:mysql://"))return false;
        try {
            URI uri=URI.create(value.substring(5));
            if(uri.getHost()==null||uri.getUserInfo()!=null||uri.getFragment()!=null||
                !uri.getPath().matches("/[A-Za-z0-9_-]+"))return false;
            var params=new TreeMap<String,String>(String.CASE_INSENSITIVE_ORDER);
            for(String field:Objects.toString(uri.getRawQuery(),"").split("&")) {
                if(field.isBlank())continue;
                String[] kv=field.split("=",2);
                if(kv.length!=2||!kv[0].matches("[A-Za-z0-9_]+")||params.putIfAbsent(kv[0],
                    URLDecoder.decode(kv[1],StandardCharsets.UTF_8))!=null)return false;
            }
            if(params.containsKey("password")||params.containsKey("user")||params.containsKey("useConfigs")
                ||params.containsKey("propertiesTransform")||params.containsKey("socketFactory"))return false;
            for(String option:List.of("allowMultiQueries","allowPublicKeyRetrieval","allowLoadLocalInfile"))
                if(!"false".equalsIgnoreCase(params.getOrDefault(option,"false")))return false;
            String ssl=params.getOrDefault("sslMode","");
            return "VERIFY_IDENTITY".equalsIgnoreCase(ssl) || local(uri.getHost()) && "REQUIRED".equalsIgnoreCase(ssl);
        } catch(IllegalArgumentException ex){return false;}
    }
}
