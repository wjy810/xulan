package cn.xulan.identity;

import cn.xulan.core.*;
import jakarta.servlet.http.*;
import java.util.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.*;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.config.annotation.*;

@Configuration
public class ApiSecurity implements WebMvcConfigurer, HandlerInterceptor, HandlerMethodArgumentResolver {
    private final Sessions sessions;
    public ApiSecurity(Sessions sessions) { this.sessions=sessions; }

    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }
    @Override public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(this);
    }
    @Override public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType()==Actor.class;
    }
    @Override public Object resolveArgument(MethodParameter p,ModelAndViewContainer container,NativeWebRequest req,WebDataBinderFactory factory) {
        return Objects.requireNonNull(req.getAttribute("actor",0));
    }
    @Override public boolean preHandle(HttpServletRequest req,HttpServletResponse res,Object handler) {
        String trace=UUID.randomUUID().toString();
        req.setAttribute("traceId",trace);
        res.setHeader("X-Trace-Id",trace);
        res.setHeader("Cache-Control","no-store, private");
        res.setHeader("Referrer-Policy","no-referrer");
        res.setHeader("X-Content-Type-Options","nosniff");
        res.setHeader("Cross-Origin-Resource-Policy","same-origin");
        String request=req.getHeader("X-Request-Id");
        if (request==null || !request.matches("[a-zA-Z0-9:_.-]{8,80}")) request=trace;
        boolean write=!"GET".equals(req.getMethod()) && !"HEAD".equals(req.getMethod());
        if (write && "cross-site".equals(req.getHeader("Sec-Fetch-Site"))) throw Failure.forbidden();
        if(Set.of("/api/health","/api/login","/api/activate").contains(req.getRequestURI())) return true;
        String token=null;
        if(req.getCookies()!=null) for(Cookie c:req.getCookies()) if(Sessions.COOKIE.equals(c.getName())) token=c.getValue();
        req.setAttribute("actor",sessions.authenticate(token,request,req.getHeader("X-CSRF-Token"),write));
        return true;
    }
}
