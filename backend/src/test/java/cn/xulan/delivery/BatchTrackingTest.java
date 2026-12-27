package cn.xulan.delivery;

import cn.xulan.core.Failure;
import cn.xulan.core.Row;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.ResolvableType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.ServletRequestDataBinder;
import static org.assertj.core.api.Assertions.*;

class BatchTrackingTest {
    private static final Instant NOW=Instant.parse("2026-12-26T23:59:59.999Z");

    private static Row sent(long id,long member) {
        return Row.id(id).with("memberId",member,"inboxId",member+50,"departmentId",10L,"regionId",7L,"jobId",8L,
            "deviceId",id,"language","zh","required",true,"result","READY","delivery","DELIVERED","deliveredAt",NOW,
            "notice","SENT","access","ACTIVE","currentJobId",9L);
    }
    private static BatchQuery.Filter filter(String receipt,String notice,String exception) {
        return new BatchQuery.Filter(10L,null,"zh","obligations",null,null,7L,8L,receipt,notice,exception);
    }

    @Test void bt26FiltersUseFrozenAttributesAndKeepWholeBatchSeparateFromTheDrill() {
        Row signed=sent(1,11).with("signedAt",NOW,"readAt",NOW);
        Row waiting=sent(2,12).with("notice","FAILED","openedAt",NOW);
        Row other=sent(3,13).with("notice","FAILED","openedAt",NOW,"regionId",5L);
        Row moved=sent(4,14).with("notice","FAILED","openedAt",NOW,"jobId",2L,"currentJobId",8L);
        var result=BatchTracking.report(List.of(signed,waiting,other,moved),List.of(),
            filter("OPENED_UNSIGNED","FAILED","NOTICE_FAILED"),NOW);
        assertThat(result.rows()).containsExactly(waiting);
        assertThat((Row)result.metrics().get("obligationStats")).containsEntry("noticeFailed",1L);
        assertThat((Row)result.batchTotals().get("stats")).containsEntry("delivered",4L);
        assertThat(BatchTracking.report(List.of(signed,waiting),List.of(),filter("SIGNED","READ","NONE"),NOW).rows())
            .containsExactly(signed);
    }

    @Test void bt26And33FilteringSignedPeopleCannotHideTheSamePersonsOutstandingObligation() {
        var rows=List.of(sent(1,7).with("signedAt",NOW),sent(2,7),sent(3,8).with("signedAt",NOW));
        var signedPeople=new BatchQuery.Filter(null,null,null,"people",null,null,null,null,"SIGNED",null,null);
        var people=BatchTracking.report(rows,List.of(),signedPeople,NOW);
        assertThat(people.rows()).extracting(Row::id).containsExactly(3L);
        var obligations=BatchTracking.report(rows,List.of(),filter("SIGNED",null,null),NOW);
        assertThat(obligations.rows()).extracting(Row::id).containsExactly(1L,3L);
    }

    @Test void bt17And27MergedInboxObjectionCountsOnceButCopyTicketOnlyAppliesToOneDelivery() {
        var rows=List.of(sent(1,7),sent(2,7),sent(3,8));
        var tickets=List.of(Row.id(101).with("memberId",7,"inboxId",57,"type","DEVICE"),
            Row.id(102).with("memberId",7,"inboxId",57,"deliveryId",2,"type","COPY"));
        var unresolved=BatchTracking.report(rows,tickets,filter(null,null,"UNRESOLVED"),NOW);
        assertThat(unresolved.rows()).hasSize(2);
        assertThat(unresolved.openIssues()).isEqualTo(2);
        assertThat((Row)unresolved.metrics().get("personStats")).containsEntry("candidates",1L);
        var copies=BatchTracking.report(rows,tickets,filter(null,null,"COPY"),NOW);
        assertThat(copies.rows()).extracting(Row::id).containsExactly(2L);
        assertThat(copies.openIssues()).isEqualTo(1);
        assertThat(copies.rows().getFirst().n("openIssues")).isEqualTo(1);
        var other=BatchTracking.report(rows,tickets,filter(null,null,"NONE"),NOW);
        assertThat(other.rows()).extracting(Row::id).containsExactly(3L);
        assertThat(other.openIssues()).isZero();
    }

    @Test void bt18And34CheckCutoffAndExcludeUnsignedAfterRevocationWithoutLosingOverdueHistory() {
        Row eligible=sent(1,1).with("dueAt",NOW,"lastReminder",NOW.minusSeconds(86400));
        Row invalid=sent(2,2).with("dueAt",NOW,"access","REVOKED","endedAt",NOW.minusMillis(1));
        Row recent=sent(3,3).with("lastReminder",NOW.minusSeconds(86399));
        Row ordinary=sent(4,4).with("required",false);
        assertThat(BatchTracking.remindSkip(eligible,true,true,NOW)).isNull();
        assertThat(BatchTracking.remindSkip(eligible,true,false,NOW)).isEqualTo("OUT_OF_SCOPE");
        assertThat(BatchTracking.remindSkip(invalid,true,true,NOW)).isEqualTo("INACTIVE");
        assertThat(BatchTracking.remindSkip(recent,true,true,NOW)).isEqualTo("RECENT");
        assertThat(BatchTracking.remindSkip(ordinary,true,true,NOW)).isEqualTo("NOT_REQUIRED");
        var rows=List.of(eligible,invalid,recent,ordinary);
        assertThat(BatchTracking.report(rows,List.of(),filter("OVERDUE","UNREAD",null),NOW).rows()).containsExactly(eligible);
        assertThat(BatchTracking.report(rows,List.of(),filter("NOT_REQUIRED",null,null),NOW).rows()).containsExactly(ordinary);
        assertThat(BatchTracking.report(rows,List.of(),filter("UNSIGNED","READ",null),NOW).rows()).isEmpty();
    }

    @Test void bt27OldSelectionJsonRetainsItsCommandIdentityAndNewFiltersBindOnGet() throws Exception {
        var mapper=new ObjectMapper();
        String json="""
            {"filters":{"departmentId":null,"deviceId":null,"language":"zh","unit":"people","deliveredFrom":null,"deliveredTo":null},"previewId":31,"metric":"signed","keyword":""}
            """.strip();
        assertThat(mapper.writeValueAsString(mapper.readValue(json,BatchExport.Selection.class))).isEqualTo(json);
        var request=new MockHttpServletRequest();
        request.addParameter("regionId","7");
        request.addParameter("jobId","8");
        request.addParameter("receipt","UNSIGNED");
        request.addParameter("notice","SENT");
        request.addParameter("exception","DEVICE");
        var binder=new ServletRequestDataBinder(null);
        binder.setTargetType(ResolvableType.forClass(BatchQuery.Filter.class));
        binder.construct(request);
        binder.bind(request);
        assertThat(binder.getBindingResult().getAllErrors()).isEmpty();
        assertThat(binder.getTarget()).isEqualTo(new BatchQuery.Filter(null,null,null,null,null,null,7L,8L,"UNSIGNED","SENT","DEVICE"));
        for(var bad:List.of(filter("bad",null,null),filter(null,"bad",null),filter(null,null,"bad"))) {
            assertThatThrownBy(bad::validate).isInstanceOf(Failure.class);
        }
    }
}
