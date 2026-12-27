package cn.xulan.delivery;

import cn.xulan.core.*;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/inbox")
public class InboxController {
    private final InboxQuery inbox;
    private final InboxService service;
    public InboxController(InboxQuery inbox,InboxService service){this.inbox=inbox;this.service=service;}
    @GetMapping public Row list(Actor a,@ModelAttribute InboxQuery.Filters filter,
        @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size){
        return inbox.list(a,filter,page,size);
    }
    @GetMapping("/{id}") public Row item(Actor a,@PathVariable long id){return inbox.detail(a,id);}
    @GetMapping("/{id}/content") public ResponseEntity<Resource> content(Actor a,@PathVariable long id,
        @RequestParam(defaultValue="false") boolean download,jakarta.servlet.http.HttpServletRequest request){
        return service.stream(a,id,download,"HEAD".equals(request.getMethod()),request.getHeader("Range"));
    }
    @PostMapping("/{id}/open") public Row open(Actor a,@PathVariable long id){return service.open(a,id);}
    public record Sign(String scope) {}
    @PostMapping("/{id}/sign") public Row sign(Actor a,@PathVariable long id,@RequestBody(required=false) Sign sign){
        return service.sign(a,id,sign==null?null:sign.scope());
    }
    @PostMapping("/{id}/issue") public Row issue(Actor a,@PathVariable long id,@RequestBody InboxService.Issue in){
        return service.issue(a,id,in);
    }
}
