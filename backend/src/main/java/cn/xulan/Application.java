package cn.xulan;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@SpringBootApplication
@EnableScheduling
@EnableAsync
public class Application {
    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(Application.class);
        DeploymentGuard.install(app);
        app.run(args);
    }

    @Bean Clock clock() { return Clock.systemUTC(); }
    @Bean PasswordEncoder passwords() { return new BCryptPasswordEncoder(11); }
}
