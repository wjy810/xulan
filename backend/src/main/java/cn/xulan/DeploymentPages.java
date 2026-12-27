package cn.xulan;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnResource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** The deployable JAR serves its own matching UI. Never rewrite an API request or a missing asset to HTML. */
@Configuration(proxyBeanMethods=false)
@ConditionalOnResource(resources="classpath:application-deployment.yml")
public class DeploymentPages implements WebMvcConfigurer {
    @Override public void addViewControllers(ViewControllerRegistry registry) {
        for(String path:new String[]{
            "/login","/account/activate","/home","/tasks","/work/files","/inbox","/inbox/{id:[0-9]+}/read",
            "/my/assets","/me/receipts","/settings/profile","/assets","/assets/archive","/assets/{id:[0-9]+}",
            "/files/transfers","/approvals","/approvals/{id:[0-9]+}","/translations","/distribution/policies",
            "/distribution/batches","/distribution/batches/new","/distribution/batches/{id:[0-9]+}/edit",
            "/distribution/batches/{id:[0-9]+}","/distribution/batches/{id:[0-9]+}/preview","/distribution/reports",
            "/distribution/issues","/distribution/changes","/distribution/recalls","/distribution/recalls/{id:[0-9]+}",
            "/distribution/expiring","/org/imports/new","/org/members","/org/members/{id:[0-9]+}","/org/products",
            "/org/dictionaries","/org/units","/org/roles","/admin/audit","/403"
        })registry.addViewController(path).setViewName("forward:/index.html");
    }

    @Bean OncePerRequestFilter browserProtection() {
        return new OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain next)
                    throws IOException, ServletException {
                res.setHeader("X-Content-Type-Options","nosniff");
                res.setHeader("Referrer-Policy","no-referrer");
                res.setHeader("X-Frame-Options","DENY");
                res.setHeader("Permissions-Policy","camera=(), microphone=(), geolocation=()");
                if(req.isSecure())res.setHeader("Strict-Transport-Security","max-age=31536000");
                res.setHeader("Content-Security-Policy","default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; "+
                    "img-src 'self' data: blob:; media-src 'self' blob:; style-src 'self' 'unsafe-inline'; "+
                    "font-src 'self' data: blob:; worker-src 'self' blob:; object-src 'none'; frame-ancestors 'none'; "+
                    "base-uri 'none'; form-action 'self'");
                res.setHeader("Cache-Control",req.getRequestURI().matches("/assets/[a-zA-Z0-9_.-]+-[a-zA-Z0-9_-]{8,}\\.(js|mjs|css)")
                    ?"public, max-age=31536000, immutable":"no-store");
                next.doFilter(req,res);
            }
        };
    }
}
