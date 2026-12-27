package cn.xulan.delivery;

import cn.xulan.core.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import static cn.xulan.delivery.BatchController.Reason;

@RestController
@RequestMapping("/api")
public class FollowUpController {
    private final FollowUp follow;
    private final RecallService recalls;
    private final BatchApproval approval;
    private final Casework cases;
    private final IssueHandling issues;
    private final BatchExport export;
    public FollowUpController(FollowUp follow,RecallService recalls,BatchApproval approval,Casework cases,IssueHandling issues,BatchExport export) {
        this.issues=issues;
        this.follow=follow;this.recalls=recalls;this.approval=approval;this.cases=cases;this.export=export;
    }
    @PostMapping("/batches/{id}/remind") public Row remind(Actor a,@PathVariable long id,@RequestBody FollowUp.Selection in){return follow.remind(a,id,in);}
    @PostMapping("/batches/{id}/retry") public Row retry(Actor a,@PathVariable long id,@RequestBody FollowUp.Selection in){return follow.retry(a,id,in);}
    @PostMapping("/batches/{id}/stop") public Row stop(Actor a,@PathVariable long id,@RequestBody Reason in){return follow.stop(a,id,in.reason());}
    @PostMapping("/batches/{id}/close") public Row close(Actor a,@PathVariable long id,@RequestBody FollowUp.Close in){return follow.close(a,id,in);}
    @PostMapping("/batches/{id}/supplement") public Row supplement(Actor a,@PathVariable long id,@RequestBody BatchApproval.Supplement in){
        return approval.supplement(a,id,in);
    }
    @PostMapping("/batches/{id}/{op:recall|recall-preview}") public Row recall(Actor a,@PathVariable long id,@PathVariable String op,@RequestBody RecallService.Request in){
        return recalls.batch(a,id,in,op.equals("recall"));
    }
    @PostMapping("/assets/{id}/files/{fileId}/{op:disable|disable-preview}") public Row disable(Actor a,@PathVariable long id,@PathVariable long fileId,
        @PathVariable String op,@RequestBody RecallService.FileRequest in){return recalls.asset(a,id,fileId,in,op.equals("disable"));}
    @PostMapping("/revisions/{id}/{op:retire|retire-preview}") public Row retire(Actor a,@PathVariable long id,
        @PathVariable String op,@RequestBody RecallService.Retirement in){return recalls.retire(a,id,in,op.equals("retire"));}
    @GetMapping("/batches/{id}/export") public ResponseEntity<byte[]> export(Actor a,@PathVariable long id,@ModelAttribute BatchQuery.Filter filter){
        return export.csv(a,id,filter);
    }
    @PostMapping("/batches/{id}/exports") public Row prepare(Actor a,@PathVariable long id,@RequestBody BatchExport.Selection in){
        return export.prepare(a,id,in);
    }
    @GetMapping("/batches/{id}/exports") public java.util.List<Row> recent(Actor a,@PathVariable long id){
        return export.recent(a,id);
    }
    @GetMapping("/exports/{id}") public Row describe(Actor a,@PathVariable long id){
        return export.describe(a,id);
    }
    @GetMapping("/exports/{id}/download") public ResponseEntity<byte[]> download(Actor a,@PathVariable long id){
        return export.download(a,id);
    }
    @GetMapping("/{kind:issues|changes}") public Row cases(Actor a,@PathVariable String kind,@ModelAttribute Casework.Filters filters,
        @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size){return cases.list(a,kind.equals("changes"),filters,page,size);}
    @PostMapping("/changes/{id}/resolve") public Row resolve(Actor a,@PathVariable long id,@RequestBody Reason in){
        return cases.resolveChange(a,id,in.reason());
    }
    @GetMapping("/issues/{id}/handling") public Row handling(Actor a,@PathVariable long id){
        return issues.details(a,id);
    }
    @PostMapping("/issues/{id}/{action:accept|transfer|resolve|close}") public Row process(Actor a,@PathVariable long id,
        @PathVariable String action,@RequestBody IssueHandling.Input in){
        return issues.process(a,id,action,in);
    }
}
