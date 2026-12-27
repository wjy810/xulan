package cn.xulan.delivery;

import cn.xulan.core.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class LifecycleController {
    private final Lifecycle lifecycle;
    public LifecycleController(Lifecycle lifecycle){this.lifecycle=lifecycle;}

    @GetMapping("/recalls")
    public Row records(Actor a,@RequestParam(defaultValue="") String q,@RequestParam(required=false) Long batchId,
                       @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        return lifecycle.recalls(a,q,batchId,page,size);
    }
    @GetMapping("/recalls/{id}")
    public Row record(Actor a,@PathVariable long id,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        return lifecycle.recall(a,id,page,size);
    }
    @PostMapping("/recalls/{id}/lines/{delivery}/retry")
    public Row retry(Actor a,@PathVariable long id,@PathVariable long delivery){return lifecycle.retry(a,id,delivery);}
    @GetMapping("/expiring")
    public Row expiring(Actor a,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="UPCOMING") String status,
                        @RequestParam(defaultValue="30") int days,@RequestParam(defaultValue="1") int page,
                        @RequestParam(defaultValue="20") int size) {
        return lifecycle.expiring(a,q,status,days,page,size);
    }
}
