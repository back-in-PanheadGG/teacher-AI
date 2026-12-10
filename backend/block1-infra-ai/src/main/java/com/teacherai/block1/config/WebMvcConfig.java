package com.teacherai.block1.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@EnableScheduling
@EnableAsync
@EnableConfigurationProperties({AiProperties.class, InfraProperties.class})
public class WebMvcConfig implements WebMvcConfigurer {

    private final TeacherAuthInterceptor teacherAuthInterceptor;

    public WebMvcConfig(TeacherAuthInterceptor teacherAuthInterceptor) {
        this.teacherAuthInterceptor = teacherAuthInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(teacherAuthInterceptor)
                .addPathPatterns("/api/**");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("http://localhost:*", "http://127.0.0.1:*")
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders(TraceIdHolder.HEADER_NAME, "Content-Disposition")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
