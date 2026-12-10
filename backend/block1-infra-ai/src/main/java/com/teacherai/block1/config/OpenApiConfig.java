package com.teacherai.block1.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Swagger / OpenAPI 聚合文档配置，按 5 个业务区块分组展示。
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI teacherAiOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Teacher-AI 互动备课系统 API 文档")
                        .version("1.0.0")
                        .description("五区块物理隔离多模块聚合 OpenAPI 文档（支持 X-Teacher-Id 教师上下文头）"));
    }

    @Bean
    public GroupedOpenApi allApisGroup() {
        return GroupedOpenApi.builder()
                .group("00-全部接口")
                .pathsToMatch("/api/**")
                .build();
    }

    @Bean
    public GroupedOpenApi block1ApiGroup() {
        return GroupedOpenApi.builder()
                .group("01-区块1-基础底座与AI网关")
                .packagesToScan("com.teacherai.block1")
                .build();
    }

    @Bean
    public GroupedOpenApi block2ApiGroup() {
        return GroupedOpenApi.builder()
                .group("02-区块2-资料解析与RAG检索")
                .packagesToScan("com.teacherai.block2")
                .build();
    }

    @Bean
    public GroupedOpenApi block3ApiGroup() {
        return GroupedOpenApi.builder()
                .group("03-区块3-对话意图与教学编排")
                .packagesToScan("com.teacherai.block3")
                .build();
    }

    @Bean
    public GroupedOpenApi block4ApiGroup() {
        return GroupedOpenApi.builder()
                .group("04-区块4-课时版本与渲染导出")
                .packagesToScan("com.teacherai.block4")
                .build();
    }

    @Bean
    public GroupedOpenApi block5ApiGroup() {
        return GroupedOpenApi.builder()
                .group("05-区块5-代码互动与运行沙箱")
                .packagesToScan("com.teacherai.block5")
                .build();
    }
}
