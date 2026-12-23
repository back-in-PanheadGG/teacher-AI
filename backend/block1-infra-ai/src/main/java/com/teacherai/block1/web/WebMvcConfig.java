package com.teacherai.block1.web;

import com.teacherai.block1.ai.AiProperties;
import com.teacherai.block1.system.InfraProperties;
import com.teacherai.block1.system.MockFlagsProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import java.security.Principal;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 区块 1 Web MVC 与基础设施总装配：
 * 注册教师身份拦截器、本地联调跨域策略、定时调度（SSE 心跳）与强类型配置属性。
 */
@Configuration
@EnableScheduling
@EnableAsync
@EnableConfigurationProperties({AiProperties.class, InfraProperties.class, MockFlagsProperties.class})
public class WebMvcConfig implements WebMvcConfigurer {

    @Bean
    Principal currentTeacher() {
        // Resolve on the request thread, never capture a teacher at startup.
        return TeacherContext::getTeacherId;
    }

    private final TeacherAuthInterceptor teacherAuthInterceptor;
    private final InfraProperties infraProperties;

    public WebMvcConfig(TeacherAuthInterceptor teacherAuthInterceptor, InfraProperties infraProperties) {
        this.teacherAuthInterceptor = teacherAuthInterceptor;
        this.infraProperties = infraProperties;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(teacherAuthInterceptor)
                .addPathPatterns("/api/**");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        var origins = infraProperties.getCorsAllowedOrigins();
        if (origins == null || origins.isEmpty()) {
            origins = new InfraProperties().getCorsAllowedOrigins();
        }
        registry.addMapping("/**")
                .allowedOriginPatterns(origins.toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders(TraceIdHolder.HEADER_NAME, "Content-Disposition", "X-TTS-Provider", "X-TTS-Cache")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
