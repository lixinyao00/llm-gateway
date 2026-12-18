package dev.llmgateway.config;

import dev.llmgateway.auth.AuthService;
import dev.llmgateway.auth.ConsoleInterceptor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {
    private final ConsoleInterceptor console;

    public WebConfig(ConsoleInterceptor console) {
        this.console = console;
    }

    @Override
    public void addInterceptors(org.springframework.web.servlet.config.annotation.InterceptorRegistry registry) {
        registry.addInterceptor(console).addPathPatterns("/api/**")
                .excludePathPatterns("/api/health", "/api/auth/register", "/api/auth/login");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        for (String path : new String[]{"/login", "/keys", "/usage", "/admin"}) {
            registry.addViewController(path).setViewName("forward:/index.html");
        }
    }

    @Bean
    ApplicationRunner createDefaultAdmin(AuthService auth) {
        return args -> auth.bootstrapAdmin();
    }
}
