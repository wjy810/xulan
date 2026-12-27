package cn.xulan.delivery;

import cn.xulan.asset.AssetService;
import cn.xulan.core.*;
import cn.xulan.identity.Access;
import cn.xulan.org.CatalogCache;
import cn.xulan.review.Decisions;
import cn.xulan.review.Manuscripts;
import cn.xulan.storage.Vault;
import cn.xulan.workspace.Deadlines;
import java.awt.image.BufferedImage;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.*;

/** Real MySQL, store and Redis. Domain operations share a transaction rolled back by the runner. */
@SpringBootTest(properties="app.scheduler=false")
@EnabledIfSystemProperty(named="xulan.integration",matches="true")
@Transactional
class DeliveryClockTest {
    static final class TestClock extends Clock {
        private Instant at;
        void set(Instant moment) { at=moment; }
        @Override public ZoneId getZone() {return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone) {return Clock.fixed(instant(),zone);}
        @Override public Instant instant() {return at==null?Instant.now():at;}
    }
    @TestConfiguration
    static class Config {
        @Bean @Primary TestClock controllable() {return new TestClock();}
    }

    @Autowired TestClock clock;
    @Autowired Db db;
    @Autowired Access access;
    @Autowired Vault vault;
    @Autowired AssetService assets;
    @Autowired Manuscripts manuscripts;
    @Autowired Decisions decisions;
    @Autowired BatchDrafts drafts;
    @Autowired BatchQuery batches;
    @Autowired InboxQuery query;
    @Autowired InboxService inbox;
    @Autowired Dispatch dispatch;
    @Autowired Deadlines deadlines;
    @Autowired ObjectProvider<StringRedisTemplate> redis;
    private long tenant;

    @BeforeEach
    void testOnly() {
        assertThat(db.one("SELECT DATABASE() AS db").s("db")).isEqualTo("xulan_test");
        tenant=db.count("SELECT id FROM tenant WHERE code='HAILAN'");
    }
    @AfterEach void resetClock(){clock.set(null);}

    private long member(String no) {
        return db.count("SELECT id FROM member WHERE tenant_id=? AND employee_no=?",tenant,no);
    }
    private long dict(String kind,String code) {
        return db.count("SELECT id FROM dictionary WHERE tenant_id=? AND kind=? AND code=?",tenant,kind,code);
    }
    private Actor who(String no) {
        return access.actor(tenant,member(no),UUID.randomUUID().toString(),"");
    }
    private long item(long batch,String no) {
        return db.count("SELECT id FROM inbox_item WHERE tenant_id=? AND batch_id=? AND member_id=?",tenant,batch,member(no));
    }
    private String open(String no,long id) throws IOException {
        var content=Objects.requireNonNull(inbox.stream(who(no),id,false).getBody());
        try (InputStream in=content.getInputStream()) {
            assertThat(ImageIO.read(in).getWidth()).isEqualTo(24);
        }
        return inbox.open(who(no),id).s("scope");
    }
    private List<Long> recipients(String prefix,long item) {
        return db.all("SELECT member_id FROM notice WHERE tenant_id=? AND unique_key=?",tenant,prefix+":"+item)
                .stream().map(row->row.n("memberId")).toList();
    }
    private void approve(long approval) {
        assertThat(decisions.decide(who("lead"),approval,new Decisions.Input("APPROVE","核对通过",null,true,null))
                .s("status")).isEqualTo("APPROVED");
    }
    private long createPlan(Instant starts,Instant ends) throws IOException {
        long device=dict("devices","C200-B");
        long category=dict("categories","MANUAL");
        long policy=db.count("SELECT id FROM policy WHERE tenant_id=? AND name='必读手册' AND active=1 ORDER BY id DESC LIMIT 1",tenant);
        long lead=member("lead");
        var bytes=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(24,12,BufferedImage.TYPE_INT_RGB),"png",bytes);
        long file=vault.upload(who("owner"),"使用说明書_Manual_操作.png",bytes.size(),()->new ByteArrayInputStream(bytes.toByteArray())).id();
        long asset=assets.save(who("owner"),null,new AssetService.AssetInput("时区验证・手順書",null,"MANUAL",category,
                null,"RESTRICTED",List.of("时钟"),"计划边界",null)).id();
        long revision=assets.revision(who("owner"),asset,null,new AssetService.RevisionInput("zh",List.of(device),false,
                "操作步骤",null,db.now(),null,null,file,null,List.of())).id();
        assets.freeze(who("owner"),revision,1);
        approve(manuscripts.submit(who("owner"),revision,new Manuscripts.Submit(lead,"核对")).id());
        var rules=new Rules("授权有效期",policy,revision,List.of(device),List.of(),false,
                List.of(member("E001"),member("E002"),member("E008")),List.of(),List.of(dict("jobs","ENGINEER")),List.of(),
                true,false,true,2,starts,ends,lead,null,null,false,null);
        long batch=drafts.save(who("owner"),null,rules).id();
        long preview=drafts.preview(who("owner"),batch).n("previewId");
        approve(drafts.submit(who("owner"),batch,new BatchDrafts.Submission(preview,lead,true,"确认暂缓")).id());
        return batch;
    }

    @Test
    @DisplayName("BT-18/34 Q08 · 生效、半程、到期与撤权逐毫秒验证，重复触发不重发")
    void remindersAndExpiry() throws IOException {
        // Use an isolated earlier window, so the timer never needs to advance other real-time test runs.
        Instant start=Instant.parse("2025-07-01T15:30:00.123Z");
        Instant end=start.plus(Duration.ofHours(3));
        clock.set(start.minusSeconds(60));
        long batch=createPlan(start,end);
        clock.set(start.minusMillis(1));
        dispatch.execute(tenant,batch);
        assertThat(db.count("SELECT COUNT(*) FROM inbox_item WHERE tenant_id=? AND batch_id=?",tenant,batch)).isZero();
        clock.set(start);
        dispatch.execute(tenant,batch);
        dispatch.execute(tenant,batch);
        assertThat(db.count("SELECT COUNT(*) FROM inbox_item WHERE tenant_id=? AND batch_id=?",tenant,batch)).isEqualTo(2);
        assertThat(db.count("SELECT COUNT(*) FROM delivery WHERE tenant_id=? AND batch_id=? AND status='HELD' AND member_id=?",
                tenant,batch,member("E008"))).isOne();
        long first=item(batch,"E001"),second=item(batch,"E002");
        var sent=db.one("SELECT delivered_at,due_at FROM inbox_item WHERE tenant_id=? AND id=?",tenant,second);
        assertThat(sent.instant("deliveredAt")).isEqualTo(start);
        assertThat(sent.instant("dueAt")).isEqualTo(start.plusSeconds(7200));
        assertThat(start.atZone(ZoneId.of("Asia/Shanghai")).getDayOfMonth()).isEqualTo(1);
        assertThat(start.atZone(ZoneId.of("Asia/Tokyo")).getDayOfMonth()).isEqualTo(2);
        inbox.sign(who("E001"),first,open("E001",first));
        String scope=open("E002",second);
        clock.set(start.plusSeconds(3600).minusMillis(1));
        deadlines.check();
        assertThat(recipients("half",second)).isEmpty();
        clock.set(start.plusSeconds(3600));
        deadlines.check();
        deadlines.check();
        assertThat(recipients("half",first)).isEmpty();
        assertThat(recipients("half",second)).containsExactly(member("E002"));
        clock.set(sent.instant("dueAt").minusMillis(1));
        deadlines.check();
        assertThat(recipients("overdue",second)).isEmpty();
        clock.set(sent.instant("dueAt"));
        deadlines.check();
        deadlines.check();
        assertThat(recipients("overdue",first)).isEmpty();
        assertThat(recipients("overdue",second)).containsExactly(member("lead"));
        assertThat(open("E002",second)).isEqualTo(scope);
        clock.set(end.minusMillis(1));
        assertThat(open("E002",second)).isEqualTo(scope);
        for(Instant at:List.of(end,end.plusMillis(1))) {
            clock.set(at);
            // Access must fail even before the periodic job has persisted EXPIRED.
            assertThatThrownBy(()->inbox.stream(who("E002"),second,false))
                    .isInstanceOfSatisfying(Failure.class,ex->assertThat(ex.code).isEqualTo("GRANT_EXPIRED"));
            assertThatThrownBy(()->inbox.sign(who("E002"),second,scope))
                    .isInstanceOfSatisfying(Failure.class,ex->assertThat(ex.code).isEqualTo("GRANT_EXPIRED"));
            deadlines.check();
            assertThat(query.detail(who("E002"),second).s("access")).isEqualTo("EXPIRED");
            assertThat(query.detail(who("E002"),second).get("signedAt")).isNull();
            Row stats=(Row)batches.detail(who("owner"),batch,BatchQuery.Filter.all()).get("stats");
            assertThat(stats.n("original")).isEqualTo(3);
            assertThat(stats.n("current")).isEqualTo(3);
            assertThat(stats.n("expired")).isEqualTo(2);
            assertThat(stats.n("delivered")).isEqualTo(2);
            assertThat(stats.n("signed")).isOne();
            assertThat(stats.n("toRemind")).isZero();
        }
    }

    @Test
    @DisplayName("AT-10 · 超限文件在读取、占用配额之前被拒绝")
    void rejectOversizeBeforeOpening() {
        var before=vault.storage(tenant);
        for(String name:List.of("文档.pdf","预览.png","培训.mp4")) {
            long bytes=(name.endsWith("mp4")?500L:100L)*1024*1024+1;
            assertThatThrownBy(()->vault.upload(who("owner"),name,bytes,()->{throw new AssertionError("stream opened");}))
                    .isInstanceOf(Failure.class).hasMessageContaining("超过大小限制");
        }
        assertThat(vault.storage(tenant)).isEqualTo(before);
    }

    @Test
    @DisplayName("Q01 · 真实 Redis 命中、隔离、到期与 MySQL 回源")
    void cacheHitAndExpiry() throws InterruptedException {
        var cache=new CatalogCache(db,redis,"integration-"+UUID.randomUUID());
        var client=redis.getObject();
        String key=cache.key(tenant,"devices",1);
        try {
            var devices=cache.list(tenant,"devices",1);
            assertThat(devices).isNotEmpty();
            assertThat(client.getExpire(key,TimeUnit.SECONDS)).isBetween(1L,600L);
            var probe=List.of(Row.id(100).with("code","CACHE","name","测试命中标记","active",true));
            client.opsForValue().set(key,db.json(probe),Duration.ofSeconds(30));
            assertThat(cache.list(tenant,"devices",1).getFirst().s("code")).isEqualTo("CACHE");
            assertThat(client.hasKey(cache.key(tenant+1,"devices",1))).isFalse();
            client.expire(key,Duration.ofMillis(20));
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3)).until(()->!Boolean.TRUE.equals(client.hasKey(key)));
            assertThat(cache.list(tenant,"devices",1)).isEqualTo(devices);
            assertThat(client.getExpire(key,TimeUnit.SECONDS)).isBetween(1L,600L);
        } finally {
            client.delete(key);
        }
    }
}
