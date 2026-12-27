package cn.xulan.workspace;

import cn.xulan.core.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class WorkspaceController {
    private final Workspace workspace;
    public WorkspaceController(Workspace workspace){this.workspace=workspace;}
    @GetMapping("/home") public Row home(Actor a){return workspace.home(a);}
    @GetMapping("/tasks") public Object tasks(Actor a,@RequestParam(required=false) Integer page,
            @RequestParam(defaultValue="20") int size) {
        Row result=workspace.tasks(a,page,size);
        return page==null?result.get("items"):result.without("counts");
    }
    @GetMapping("/messages") public Row messages(Actor a,@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size){
        return workspace.messages(a,q,page,size);
    }
    @PostMapping("/messages/{id}/read") public Row read(Actor a,@PathVariable long id){return workspace.read(a,id);}
}
