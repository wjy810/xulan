package cn.xulan.identity;

import cn.xulan.core.*;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class AccountController {
    private final Sessions sessions;
    private final Access access;
    private final Actions actions;
    private final Db db;
    public AccountController(Sessions sessions,Access access,Actions actions,Db db) {
        this.sessions=sessions;this.access=access;this.actions=actions;this.db=db;
    }
    private volatile boolean ready;
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void ready(){ready=true;}
    @GetMapping("/health") public Row health() {
        if(!ready) throw new Failure(503,"STARTING","正在初始化工作区");
        db.count("SELECT 1");
        return Row.of("status","UP");
    }
    @PostMapping("/login") public Row login(@RequestBody Sessions.Login credentials,
            @CookieValue(name=Sessions.COOKIE,required=false) String oldToken,HttpServletResponse response,HttpServletRequest request) {
        Sessions.Result result=sessions.signIn(credentials,UUID.randomUUID().toString(),oldToken,request.getRemoteAddr());
        response.addHeader("Set-Cookie",sessions.cookie(result.token()));
        return result.user();
    }
    @PostMapping("/activate") public Row activate(@RequestBody Sessions.Activate body,HttpServletRequest request) {
        return sessions.activate(body,UUID.randomUUID().toString(),request.getRemoteAddr());
    }
    @GetMapping("/me") public Row me(Actor a) { return access.me(a); }
    @PostMapping("/logout") public Row logout(@CookieValue(Sessions.COOKIE) String token,HttpServletResponse response) {
        sessions.logout(token);
        response.addHeader("Set-Cookie",sessions.cookie(""));
        return Row.of("ok",true);
    }
    @PostMapping("/profile") public Row save(Actor a,@RequestBody Sessions.Profile p) {
        return sessions.profile(a,p);
    }
    @GetMapping("/requests/{key}") public Row request(Actor a,@PathVariable String key) {
        return actions.result(a,key);
    }
}
