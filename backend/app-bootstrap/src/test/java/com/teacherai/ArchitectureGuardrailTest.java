package com.teacherai;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.block1.web.ActorContextHolder;
import com.teacherai.block5.runtime.mock.MockCodeSandboxController;
import com.teacherai.block6.repository.LecturePublicationRepository;
import com.teacherai.block6.service.CourseLectureService;
import com.teacherai.block6.service.DemoPublicationInitializer;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.ProjectDTO;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.common.UserRole;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.sandbox.CreateCodeSessionRequest;
import com.teacherai.contract.sandbox.DebugCommandRequest;
import com.teacherai.contract.sandbox.DebugCommandType;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Table;
import jakarta.persistence.metamodel.EntityType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 八区块架构守护测试（Architecture Guardrails）：
 * 将团队文档中的架构红线转化为可执行自动化测试，每次 {@code mvn test} 自动兜底，防止分组开发破坏边界。
 */
@SpringBootTest(properties = {
        "app.ai.mock=true",
        "teacherai.mock.block1-ai=true",
        "teacherai.mock.block2-rag=true",
        "spring.datasource.url=jdbc:h2:mem:arch_guardrail;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
class ArchitectureGuardrailTest {

    private static final Pattern BLOCK_IMPORT = Pattern.compile("^\\s*import\\s+(?:static\\s+)?com\\.teacherai\\.(block[1-8])\\.");

    private static final Map<String, String> MODULE_TO_BLOCK = Map.of(
            "block1-infra-ai", "block1",
            "block2-knowledge-rag", "block2",
            "block3-orchestration", "block3",
            "block4-lesson-export", "block4",
            "block5-code-sandbox", "block5",
            "block6-course-lecture", "block6",
            "block7-realtime-qa", "block7",
            "block8-adaptive-learning", "block8"
    );

    private static final Map<String, String> BLOCK_TO_TABLE_PREFIX = Map.of(
            "block1", "sys_",
            "block2", "kb_",
            "block3", "chat_",
            "block4", "lesson_",
            "block5", "sandbox_",
            "block6", "lecture_",
            "block7", "qa_",
            "block8", "learn_"
    );

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    @DisplayName("红线 1：八区块业务源码严禁跨模块 import 其它区块内部类（必须仅通过 common-contract 通信）")
    void blocksNeverImportOtherBlocksInternals() throws IOException {
        Path backendRoot = resolveBackendRoot();
        List<String> violations = new ArrayList<>();

        for (Map.Entry<String, String> entry : MODULE_TO_BLOCK.entrySet()) {
            String module = entry.getKey();
            String ownBlock = entry.getValue();
            Path srcMain = backendRoot.resolve(module).resolve("src/main/java");
            assertThat(srcMain).isDirectory();
            for (Path javaFile : listJavaFiles(srcMain)) {
                List<String> lines = Files.readAllLines(javaFile);
                for (int i = 0; i < lines.size(); i++) {
                    Matcher matcher = BLOCK_IMPORT.matcher(lines.get(i));
                    if (matcher.find() && !ownBlock.equals(matcher.group(1))) {
                        violations.add(backendRoot.relativize(javaFile) + ":" + (i + 1) + " -> " + lines.get(i).trim());
                    }
                }
            }
        }

        // common-contract 也不允许反向依赖任何区块
        Path contractSrc = backendRoot.resolve("common-contract/src/main/java");
        for (Path javaFile : listJavaFiles(contractSrc)) {
            List<String> lines = Files.readAllLines(javaFile);
            for (int i = 0; i < lines.size(); i++) {
                if (BLOCK_IMPORT.matcher(lines.get(i)).find()) {
                    violations.add(backendRoot.relativize(javaFile) + ":" + (i + 1) + " -> " + lines.get(i).trim());
                }
            }
        }

        assertThat(violations)
                .as("检测到违反八区块物理隔离红线的跨模块 import")
                .isEmpty();
    }

    @Test
    @DisplayName("红线 2：八区块 JPA @Entity 表名必须严格遵循模块表前缀")
    void entitiesStrictlyObeyBlockTablePrefix() {
        List<String> violations = new ArrayList<>();
        assertThat(BLOCK_TO_TABLE_PREFIX.keySet()).containsExactlyInAnyOrderElementsOf(MODULE_TO_BLOCK.values());
        List<String> scanned = new ArrayList<>();

        for (EntityType<?> entityType : entityManagerFactory.getMetamodel().getEntities()) {
            Class<?> javaType = entityType.getJavaType();
            String pkg = javaType.getPackageName();
            String block = BLOCK_TO_TABLE_PREFIX.keySet().stream()
                    .filter(b -> pkg.startsWith("com.teacherai." + b + ".") || pkg.equals("com.teacherai." + b))
                    .findFirst()
                    .orElse(null);
            if (block == null) {
                continue;
            }
            scanned.add(block);
            Table table = javaType.getAnnotation(Table.class);
            String tableName = table == null ? "" : table.name();
            String requiredPrefix = BLOCK_TO_TABLE_PREFIX.get(block);
            if (!tableName.startsWith(requiredPrefix)) {
                violations.add(javaType.getName() + " 声明了越界表名: '" + tableName
                        + "'（应以 " + requiredPrefix + " 开头）");
            }
        }

        assertThat(entityManagerFactory.getMetamodel().getEntities()).isNotEmpty();
        // Block 4、5 当前没有 JPA 实体，新增实体仍须通过上面的前缀检查。
        assertThat(scanned).contains("block1", "block2", "block3", "block6", "block7", "block8");
        assertThat(violations)
                .as("检测到违反数据库表前缀隔离红线的 JPA 实体")
                .isEmpty();
    }

    @Test
    @DisplayName("双模式隔离：默认 Mock 模式下（teacherai.mock.block2-rag=true）不加载 Block2 真实解析线程池与真实组件")
    void mockModeDoesNotInstantiateRealBlock2PipelineBeans() {
        assertThat(applicationContext.containsBean("mockMaterialController")).isTrue();
        assertThat(applicationContext.containsBean("mockKnowledgeRetrievalService")).isTrue();
        assertThat(applicationContext.containsBean("materialController")).isFalse();
        assertThat(applicationContext.containsBean("materialParseWorker")).isFalse();
        assertThat(applicationContext.containsBean("materialParseExecutor")).isFalse();
    }

    @Test
    void corsOriginsBindFromEnvironmentAndIndexedOverrides() throws IOException {
        var env = new MockEnvironment().withProperty("FANYA_ALLOWED_ORIGINS", "https://a.example,https://b.example");
        new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml"))
                .forEach(env.getPropertySources()::addLast);
        assertThat(Binder.get(env).bind("app.infra", InfraProperties.class).get().getCorsAllowedOrigins())
                .containsExactly("https://a.example", "https://b.example");
        env.setProperty("app.infra.cors-allowed-origins[0]", "https://c.example");
        env.setProperty("app.infra.cors-allowed-origins[1]", "https://d.example");
        assertThat(Binder.get(env).bind("app.infra", InfraProperties.class).get().getCorsAllowedOrigins())
                .containsExactly("https://c.example", "https://d.example");
    }

    @Test
    void demoPublicationRequiresEmptyRepositoryAndExistingSnapshot() {
        var publications = mock(LecturePublicationRepository.class);
        var snapshots = mock(LessonSnapshotQueryService.class);
        var projects = mock(ProjectOwnershipChecker.class);
        var lectures = mock(CourseLectureService.class);
        new DemoPublicationInitializer(false, publications, snapshots, projects, lectures).run(null);
        verifyNoInteractions(publications, snapshots, projects, lectures);

        String project = "proj-demo-001";
        var snapshot = mock(LessonSnapshotDTO.class);
        when(snapshot.versionId()).thenReturn("demo-v1");
        when(snapshots.findLatestVersionSnapshot(project)).thenReturn(Optional.empty()).thenReturn(Optional.of(snapshot));
        when(projects.requireOwnedProject(project)).thenReturn(
                new ProjectDTO(project, "demo", "综合", "teacher-demo-01", null, null));
        when(publications.count()).thenReturn(0L, 0L, 0L, 1L);
        var runner = new DemoPublicationInitializer(true, publications, snapshots, projects, lectures);
        runner.run(null);
        verifyNoInteractions(lectures);
        runner.run(null);
        verifyNoInteractions(lectures);
        runner.afterRunners();
        verify(lectures).publishCourse(new CourseLectureService.PublishCourseRequest(
                project, "demo-v1", null, null, null, null));
        runner.run(null);
        verifyNoMoreInteractions(lectures);
    }

    @Test
    void seededDemoHasReadableLectureSegments() {
        var lectures = applicationContext.getBean(CourseLectureService.class);
        var demos = lectures.listPublishedCourses().stream()
                .filter(course -> "proj-demo-001".equals(course.projectId())).toList();
        assertThat(demos).hasSize(1);
        var demo = demos.getFirst();
        assertThat(demo.teacherId()).isEqualTo("teacher-demo-01");
        assertThat(lectures.getPublishedCoursePackage(demo.publicationId()).script().segments()).isNotEmpty();
    }

    @Test
    void mockSandboxEnforcesPublicationAndSessionOwnership() {
        var sandbox = applicationContext.getBean(MockCodeSandboxController.class);
        var lectures = applicationContext.getBean(CourseLectureService.class);
        var demo = lectures.listPublishedCourses().stream()
                .filter(c -> "proj-demo-001".equals(c.projectId()))
                .findFirst()
                .orElseThrow();
        var alice = new ActorContext("a", UserRole.STUDENT, null, "a", null, null, false);
        var step = new DebugCommandRequest(DebugCommandType.STEP, List.of());
        try {
            ActorContextHolder.set(alice);
            assertForbidden(() -> sandbox.createSession(new CreateCodeSessionRequest("unpublished", null, "x=1", "python")));
            assertForbidden(() -> sandbox.createSession(new CreateCodeSessionRequest(null, null, "x=1", "python")));
            String id = sandbox.createSession(new CreateCodeSessionRequest(demo.versionId(), null, "x=1", "python")).data().sessionId();
            ActorContextHolder.set(new ActorContext("b", UserRole.STUDENT, null, "b", null, null, false));
            assertForbidden(() -> sandbox.streamEvents(id));
            assertForbidden(() -> sandbox.sendCommand(id, step));
            assertForbidden(() -> sandbox.closeSession(id));
            ActorContextHolder.set(new ActorContext("student:a", UserRole.TEACHER, "student:a", null, null, null, false));
            assertForbidden(() -> sandbox.closeSession(id));
            ActorContextHolder.set(alice);
            sandbox.sendCommand(id, step);
            sandbox.closeSession(id);
        } finally {
            ActorContextHolder.clear();
        }
    }

    private void assertForbidden(Runnable action) {
        assertThatExceptionOfType(BusinessException.class).isThrownBy(action::run)
                .satisfies(ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    private Path resolveBackendRoot() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        if (Files.isDirectory(cwd.resolve("common-contract"))) {
            return cwd;
        }
        Path parent = cwd.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("common-contract"))) {
            return parent;
        }
        throw new IllegalStateException("无法定位 backend 根目录，当前目录: " + cwd);
    }

    private List<Path> listJavaFiles(Path root) throws IOException {
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .toList();
        }
    }
}
