package cn.xulan.review;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.stereotype.Service;
import static cn.xulan.core.Failure.*;

@Service
public class Decisions {
    public record Input(String action,String reason,Long reviewerId,boolean confirmGaps,Long previousReviewerId) {}
    private final Db db;
    private final Actions actions;
    private final Approvals approvals;
    private final List<ReviewTarget> targets;

    public Decisions(Db db,Actions actions,Approvals approvals,List<ReviewTarget> targets) {
        this.db=db;this.actions=actions;this.approvals=approvals;this.targets=targets;
    }
    public Row decide(Actor a,long id,Input in) {
        return actions.run(a,"approval.decision."+id,in,()->{
            Row p=db.one("SELECT * FROM approval WHERE tenant_id=? AND id=? FOR UPDATE",a.tenant(),id);
            String action=required(in.action,20,"决定");
            String reason=action.equals("RETURN")||action.equals("REASSIGN")?
                required(in.reason,500,"原因"):limited(in.reason,500,"审批意见");
            boolean sender=p.n("applicantId")==a.id();
            if(!p.is("status","PENDING")) {
                allow(sender || p.n("reviewerId")==a.id());
                throw conflict("DECIDED","本轮审批已处理，请刷新查看最终决定");
            }
            if(action.equals("REASSIGN")) {
                check(in.reviewerId!=null,"请指定接替人");
                approvals.reassign(a,p,in.reviewerId,in.previousReviewerId,reason);
                return Row.id(id).with("status","PENDING");
            }
            String desired=switch(action) {
                case "APPROVE" -> "APPROVED";
                case "RETURN" -> "RETURNED";
                case "CANCEL" -> "CANCELLED";
                default -> throw bad("请选择有效的审批操作");
            };
            Row snapshot=db.parse(p.s("snapshot"),Row.class);
            if(action.equals("CANCEL")) approvals.requireApplicant(a,p,snapshot);
            else {
                allow(!sender && a.id()==p.n("reviewerId"));
                approvals.eligible(a,a.id(),p.s("type"),p.n("assetId"));
                if(p.is("type","BATCH","SUPPLEMENT")) approvals.requireScope(a,"approve",snapshot);
            }
            ReviewTarget target=targets.stream().filter(x->x.handles(p.s("type"))).findFirst().orElseThrow(Failure::missing);
            String actual=target.apply(a,p,snapshot,desired,in.confirmGaps);
            changed(db.update("""
                UPDATE approval SET status=?,opinion=?,decided_at=? WHERE tenant_id=? AND id=? AND status='PENDING'
                """,actual,reason,db.now(),a.tenant(),id));
            String label=switch(actual) {
                case "APPROVED" -> "审批通过";
                case "RETURNED" -> "审批退回";
                case "STALE" -> "审批失效，需重新提交";
                default -> "撤回申请";
            };
            actions.log(a,"APPROVAL",id,label,p.s("type")+" · 第 "+p.n("round")+" 轮",reason);
            actions.notify(a.tenant(),p.n("applicantId"),label,p.s("title"),"/approvals/"+id,"decision:"+id);
            return Row.id(id).with("status",actual,"targetId",p.n("targetId"));
        });
    }
}
