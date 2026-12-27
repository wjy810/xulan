package cn.xulan.delivery;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class BatchController {
    private final Policies policies;
    private final BatchQuery query;
    private final BatchDrafts drafts;
    private final PreviewJobs jobs;
    public BatchController(Policies policies,BatchQuery query,BatchDrafts drafts,PreviewJobs jobs) {
        this.jobs=jobs;
        this.policies=policies;this.query=query;this.drafts=drafts;
    }
    public record Reason(String reason) {}
    @PostMapping("/batches/{id}/discard") public Row discard(Actor a,@PathVariable long id,@RequestBody BatchDrafts.Discard in) {
        return drafts.discard(a,id,in);
    }
    @GetMapping("/policies") public List<Row> list(Actor a){return policies.list(a);}
    @PostMapping({"/policies","/policies/{id}"}) public Row policy(Actor a,@PathVariable(required=false) Long id,@RequestBody Policies.Input in) {
        return policies.save(a,id,in);
    }
    @GetMapping("/policies/{id}/usage") public Row usage(Actor a,@PathVariable long id){return policies.usage(a,id);}
    @PostMapping({"/policies/validate","/policies/{id}/validate"})
    public Row validate(Actor a,@PathVariable(required=false) Long id,@RequestBody Policies.Input in){
        return policies.validate(a,id,in);
    }
    @PostMapping("/policies/{id}/disable") public Row disable(Actor a,@PathVariable long id,@RequestBody Policies.Disable in){
        return policies.disable(a,id,in);
    }
    @GetMapping("/batches") public Row batches(Actor a,@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        return query.list(a,q,status,page,size);
    }
    @GetMapping("/batches/{id}") public Row detail(Actor a,@PathVariable long id,@ModelAttribute BatchQuery.Filter filter){
        return query.detail(a,id,filter);
    }
    @GetMapping("/batches/{id}/progress") public Row progress(Actor a,@PathVariable long id){return query.progress(a,id);}
    @GetMapping("/batches/{id}/preview") public Row previewPage(Actor a,@PathVariable long id,@RequestParam long previewId,
            @ModelAttribute BatchQuery.Filter filter,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        return query.preview(a,id,previewId,filter,page,size);
    }
    @PostMapping({"/batches","/batches/{id}"}) public Row save(Actor a,@PathVariable(required=false) Long id,@RequestBody Rules in) {
        return drafts.save(a,id,in);
    }
    @PostMapping("/batches/{id}/preview") public Row preview(Actor a,@PathVariable long id,
            @RequestBody(required=false) PreviewJobs.Request input){
        return input!=null&&input.background()?jobs.submit(a,id,input):drafts.preview(a,id);
    }
    @GetMapping("/batches/{id}/preview-jobs/{job}") public Row progress(Actor a,@PathVariable long id,@PathVariable long job){
        return jobs.status(a,id,job);
    }
    @PostMapping("/batches/{id}/submit") public Row submit(Actor a,@PathVariable long id,@RequestBody BatchDrafts.Submission in) {
        return drafts.submit(a,id,in);
    }
}
