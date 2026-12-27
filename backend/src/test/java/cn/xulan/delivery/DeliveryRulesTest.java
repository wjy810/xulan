package cn.xulan.delivery;

import cn.xulan.core.Failure;
import cn.xulan.core.Row;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DeliveryRulesTest {
    private static final Instant NOW=Instant.parse("2026-12-26T23:59:59.999Z");

    private Rules rules(boolean required,int hours,List<Long> members) {
        return new Rules("设备手册",1L,2L,List.of(2L,1L,2L),List.of(10L),true,
            members,List.of(99L),List.of(3L),List.of(4L),required,false,true,hours,null,null,7L,null,null,false,null);
    }
    private Row line(long member,String delivery,String access) {
        return Row.of("memberId",member,"required",true,"result",delivery.equals("HELD")?"HELD":"READY",
            "delivery",delivery,"access",access);
    }

    @Test void bt06And26KeepOriginalCurrentAndSigningDenominatorsSeparate() {
        List<Row> rows=new ArrayList<>();
        for(int i=1;i<=7;i++) {
            var row=line(i,"DELIVERED","ACTIVE").with("openedAt",NOW);
            if(i<=5)row.with("signedAt",NOW);
            rows.add(row);
        }
        rows.add(line(8,"HELD","NONE").with("gap",true));
        rows.add(line(9,"HELD","NONE").with("gap",true));
        rows.add(line(10,"NONE","NONE").with("result","KEEP"));
        rows.add(line(11,"NONE","NONE").with("result","EXCLUDE"));
        rows.add(line(12,"NONE","NONE").with("result","EXCLUDE"));
        for(boolean people:List.of(true,false)) {
            Row stats=BatchStats.measure(rows,people,NOW);
            assertThat(stats.n("candidates")).isEqualTo(12);
            assertThat(stats.n("original")).isEqualTo(9);
            assertThat(stats.n("toRemind")).isEqualTo(2);
            assertThat(stats.n("opened")).isEqualTo(7);
            assertThat(stats.n("openedUnsigned")).isEqualTo(2);
            assertThat(stats.n("gaps")).isEqualTo(2);
            assertThat(stats).containsEntry("coverage",77.8).containsEntry("signRate",71.4).containsEntry("completion",55.6);
        }
    }

    @Test void bt07And33SeparateDeviceObligationsButDeduplicatePerPerson() {
        var signed=line(1,"DELIVERED","ACTIVE").with("deviceId",1,"signedAt",NOW);
        var unsigned=line(1,"DELIVERED","ACTIVE").with("deviceId",2);
        var both=List.of(signed,unsigned);
        var people=BatchStats.measure(both,true,NOW);
        var devices=BatchStats.measure(both,false,NOW);
        assertThat(people.n("delivered")).isEqualTo(1);
        assertThat(people.n("signed")).isZero();
        assertThat(people.n("toRemind")).isEqualTo(1);
        assertThat(devices.n("current")).isEqualTo(2);
        assertThat(devices).containsEntry("signRate",50.0);
        unsigned.with("access","REVOKED");
        assertThat(BatchStats.measure(both,false,NOW).n("toRemind")).isZero();
        assertThat(BatchStats.measure(both,false,NOW).n("original")).isEqualTo(2);
    }

    @Test void bt10And20CancellationBeforeDeliveryDoesNotEraseOriginalOrInflateCoverage() {
        var rows=List.of(line(1,"DELIVERED","ACTIVE"),line(2,"HELD","NONE"),line(3,"CANCELLED","NONE"));
        var result=BatchStats.measure(rows,false,NOW);
        assertThat(result.n("original")).isEqualTo(3);
        assertThat(result.n("cancelled")).isEqualTo(1);
        assertThat(result.n("current")).isEqualTo(2);
        assertThat(result).containsEntry("coverage",50.0);
    }

    @Test void bt28AdvisoryNoticesAndEmptyReportsHaveNoSigningRate() {
        Row empty=BatchStats.measure(List.of(),false,NOW);
        assertThat(empty.get("coverage")).isNull();
        Row sent=line(1,"DELIVERED","ACTIVE").with("required",false);
        Row stats=BatchStats.measure(List.of(sent),true,NOW);
        assertThat(stats).containsEntry("coverage",100.0);
        assertThat(stats.get("completion")).isNull();
        assertThat(stats.get("signRate")).isNull();
        assertThat(BatchStats.remindable(sent)).isFalse();
        assertThat(rules(false,48,List.of()).hours()).isZero();
    }

    @Test void bt26PersonDrillsCountOnlyContributingObligationsAndRespectReminderCooldown() {
        var first=line(1,"DELIVERED","ACTIVE").with("signedAt",NOW,"openedAt",NOW,"previous","—");
        var second=line(1,"DELIVERED","ACTIVE").with("openedAt",NOW,"canRemind",false);
        var added=line(2,"DELIVERED","ACTIVE").with("result","HELD","openedAt",NOW,"signedAt",NOW);
        var replacing=line(3,"DELIVERED","ACTIVE").with("retiring",List.of(22L),"canRemind",true);
        var totals=BatchStats.details(List.of(first,second,added,replacing),NOW);
        var people=(Row)totals.get("personStats");
        var items=(Row)totals.get("obligationStats");
        assertThat(items.n("signed")).isEqualTo(2);
        assertThat(people.n("signed")).isEqualTo(1);
        assertThat(people.n("readyReplacing")).isEqualTo(1);
        assertThat(people.n("openedUnsigned")).isEqualTo(1);
        assertThat(people.n("toRemind")).isEqualTo(2);
        assertThat(people.n("remindNow")).isEqualTo(1);
        assertThat(((List<?>)first.get("personMetrics")).contains("signed")).isFalse();
        assertThat(((List<?>)first.get("obligationMetrics")).contains("signed")).isTrue();
        assertThat(((List<?>)second.get("personMetrics")).contains("unsigned")).isTrue();
        assertThat(((List<?>)added.get("obligationMetrics")).contains("held")).isFalse();
        assertThat(((List<?>)added.get("personMetrics")).contains("signed")).isTrue();
    }

    @Test void q08DeliveryWindowIncludesStartExcludesEndAndSkipsUndelivered() {
        var window=new BatchQuery.Filter(null,null,null,"people",NOW,NOW.plusSeconds(1));
        window.validate();
        assertThat(window.matchesTime(null)).isFalse();
        assertThat(window.matchesTime(Row.of("deliveredAt",NOW))).isTrue();
        assertThat(window.matchesTime(Row.of("deliveredAt",NOW.plusSeconds(1)))).isFalse();
        assertThatThrownBy(()->new BatchQuery.Filter(null,null,null,null,NOW,NOW).validate()).isInstanceOf(Failure.class);
    }

    @Test void bt34ExpirationAndRevocationKeepReceiptsAndDoNotInviteReminders() {
        var signed=line(1,"DELIVERED","REVOKED").with("signedAt",NOW,"dueAt",NOW);
        var expired=line(2,"DELIVERED","EXPIRED").with("dueAt",NOW);
        var rows=List.of(signed,expired);
        var stats=BatchStats.measure(rows,false,NOW);
        assertThat(stats.n("late")).isEqualTo(1);
        assertThat(stats.n("overdue")).isEqualTo(1);
        assertThat(stats.n("expired")).isEqualTo(1);
        assertThat(stats.n("signed")).isEqualTo(1);
        assertThat(stats.n("delivered")).isEqualTo(2);
        assertThat(stats.n("active")).isZero();
        assertThat(stats.n("toRemind")).isZero();
        assertThat(BatchStats.measure(rows,false,NOW.minusMillis(1)).n("overdue")).isZero();
    }

    @Test void bt05And34RequireTheFullSigningWindowAndUseAnExclusiveEnd() {
        Rules mandatory=rules(true,48,List.of());
        Rules notice=rules(false,48,List.of());
        Instant end=NOW.plus(Duration.ofHours(48));
        assertThat(ReleaseFiles.enough(NOW,end,mandatory)).isTrue();
        assertThat(ReleaseFiles.enough(NOW.plusMillis(1),end,mandatory)).isFalse();
        assertThat(ReleaseFiles.enough(end.minusMillis(1),end,notice)).isTrue();
        assertThat(ReleaseFiles.enough(end,end,notice)).isFalse();
        assertThat(ReleaseFiles.enough(end.plusMillis(1),end,notice)).isFalse();
        assertThat(ReleaseFiles.enough(end,null,mandatory)).isTrue();
        assertThatThrownBy(()->rules(true,0,List.of())).isInstanceOf(Failure.class);
        assertThatThrownBy(()->rules(true,9000,List.of())).isInstanceOf(Failure.class);
        assertThatThrownBy(()->rules(true,48,List.of(0L))).isInstanceOf(Failure.class);
    }

    @Test void bt07And10ExplicitAndDepartmentSelectionStillRespectExclusionJobAndEmployment() {
        Rules r=rules(true,48,List.of(3L,1L,1L,99L));
        assertThat(r.memberIds()).containsExactly(1L,3L,99L);
        assertThat(r.deviceIds()).containsExactly(1L,2L);
        var p=Row.id(1).with("employed",true,"status","ACTIVE","departmentId",10L,
            "jobId",3L,"regionId",4L,"serviceIds","1,2");
        var named=new Eligibility.Audience(Set.of(),Set.of(0L));
        var selected=new Eligibility.Audience(Set.of(10L),Set.of(10L));
        assertThat(Eligibility.reason(p,r,named,2)).isEmpty();
        assertThat(Eligibility.reason(p,r,named,0)).isEmpty();
        assertThat(Eligibility.reason(p,r,named,3)).contains("设备");
        assertThat(Eligibility.reason(p,r,new Eligibility.Audience(Set.of(),Set.of(20L)),2)).contains("策略");
        p.with("id",99L);
        assertThat(Eligibility.reason(p,r,selected,2)).contains("排除");
        p.with("id",5L);
        assertThat(Eligibility.reason(p,r,named,2)).contains("组织");
        p.with("jobId",1L);
        assertThat(Eligibility.reason(p,r,selected,2)).contains("岗位");
        p.with("status","DISABLED");
        assertThat(Eligibility.reason(p,r,selected,2)).contains("不可用");
        p.with("employed",false);
        assertThat(Eligibility.reason(p,r,selected,2)).contains("离职");
    }
}
