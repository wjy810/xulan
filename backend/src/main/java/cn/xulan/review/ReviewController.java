package cn.xulan.review;

import cn.xulan.core.*;
import org.springframework.web.bind.annotation.*;
import static cn.xulan.review.Manuscripts.*;

@RestController
@RequestMapping("/api")
public class ReviewController {
    private final Manuscripts manuscripts;
    private final Decisions decisions;
    private final Approvals approvals;
    public ReviewController(Manuscripts manuscripts,Decisions decisions,Approvals approvals) {
        this.manuscripts=manuscripts;this.decisions=decisions;this.approvals=approvals;
    }
    @PostMapping("/revisions/{id}/submit") public Row submit(Actor a,@PathVariable long id,@RequestBody Submit in) {
        return manuscripts.submit(a,id,in);
    }
    @PostMapping("/revisions/{id}/translations") public Row assign(Actor a,@PathVariable long id,@RequestBody Assign in) {
        return manuscripts.assign(a,id,in);
    }
    @PostMapping("/translations/{id}/reassign") public Row reassign(Actor a,@PathVariable long id,@RequestBody Reassign in) {
        return manuscripts.reassign(a,id,in);
    }
    @GetMapping("/translations") public Row tasks(Actor a,@RequestParam(defaultValue="") String q,
           @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="1") int page,
           @RequestParam(defaultValue="20") int size,@RequestParam(required=false) Long id) {
        return manuscripts.translations(a,q,status,id,page,size);
    }
    @PostMapping("/translations/{id}/{action:draft|submit}") public Row translate(Actor a,@PathVariable long id,
            @PathVariable String action,@RequestBody TranslationInput in){
        return manuscripts.translate(a,id,in,action.equals("draft"));
    }
    @GetMapping("/approvals") public Row approvals(Actor a,@RequestParam(defaultValue="pending") String tab,
           @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="1") int page,
           @RequestParam(defaultValue="20") int size) {return approvals.list(a,tab,q,page,size);}
    @GetMapping("/approvals/{id}") public Row detail(Actor a,@PathVariable long id){return approvals.detail(a,id);}
    @PostMapping("/approvals/{id}/decision") public Row decide(Actor a,@PathVariable long id,@RequestBody Decisions.Input in){
        return decisions.decide(a,id,in);
    }
}
