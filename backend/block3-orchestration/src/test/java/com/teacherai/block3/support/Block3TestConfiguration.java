package com.teacherai.block3.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.ObjectMapper;

/** 仅供 block3 模块测试使用的外部接口桩，全部面向 common-contract，不引入其他区块实现。 */
@TestConfiguration(proxyBeanMethods = false)
public class Block3TestConfiguration {

    @Bean
    public FakeProjectOwnershipChecker projectOwnershipChecker() {
        return new FakeProjectOwnershipChecker();
    }

    @Bean
    public RecordingTaskEventPublisher taskEventPublisher() {
        return new RecordingTaskEventPublisher();
    }

    @Bean
    public FakeKnowledgeRetrievalService knowledgeRetrievalService() {
        return new FakeKnowledgeRetrievalService();
    }

    @Bean
    public FakeLessonVersionService lessonVersionService() {
        return new FakeLessonVersionService();
    }

    @Bean
    public ScriptedModelAdapterClient scriptedModelAdapterClient(ObjectMapper objectMapper) {
        return new ScriptedModelAdapterClient(objectMapper);
    }
}
