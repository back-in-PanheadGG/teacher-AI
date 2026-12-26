package com.teacherai.block5.controller;

import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.UserRole;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.sandbox.CreateCodeSessionRequest;
import com.teacherai.contract.sandbox.DebugCommandRequest;
import com.teacherai.contract.sandbox.DebugCommandType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PythonSandboxHardeningTest {

    private static <T> ObjectProvider<T> providerOf(T instance) {
        @SuppressWarnings("unchecked")
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }

    @Test
    void studentRequestFailsClosedWhenPublishedCourseServiceIsUnavailable() {
        ActorContextProvider actors = mock(ActorContextProvider.class);
        when(actors.currentActor()).thenReturn(
                new ActorContext("stu-1", UserRole.STUDENT, null, "stu-1", null, null, false));

        PythonSandboxController controller = new PythonSandboxController(
                mock(LessonCodeQueryService.class), null, JsonMapper.builder().build(),
                () -> "teacher-1", "python", providerOf(actors), providerOf(null));

        assertThatThrownBy(() -> controller.create(new CreateCodeSessionRequest(
                "ver-1", "blk-1", "print(1)", "python")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);
        assertThat(controller.availableGlobalSlots()).isEqualTo(PythonSandboxController.MAX_GLOBAL_SESSIONS);
    }

    @Test
    void concurrentPerUserQuotaIsAtomicAndRevokedPublicationTerminatesExistingSession() throws Exception {
        ActorContextProvider actors = mock(ActorContextProvider.class);
        when(actors.currentActor()).thenReturn(
                new ActorContext("stu-concurrent", UserRole.STUDENT, null, "stu-concurrent", null, null, false));

        PublishedCourseQueryService courses = mock(PublishedCourseQueryService.class);
        AtomicBoolean published = new AtomicBoolean(true);
        when(courses.isCodeSandboxAllowedForPublishedVersion("ver-pub")).thenAnswer(inv -> published.get());

        PythonSandboxController controller = new PythonSandboxController(
                mock(LessonCodeQueryService.class), null, JsonMapper.builder().build(),
                () -> "teacher-1", "python", providerOf(actors), providerOf(courses));

        // 1. AST security failure releases quota immediately
        assertThatThrownBy(() -> controller.create(new CreateCodeSessionRequest(
                "ver-pub", null, "import os\nprint(os.getcwd())", "python")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SANDBOX_SECURITY_BLOCKED);
        assertThat(controller.availableGlobalSlots()).isEqualTo(PythonSandboxController.MAX_GLOBAL_SESSIONS);
        assertThat(controller.activeSessionCountForOwner(true, "stu-concurrent")).isZero();

        // 2. 6 concurrent creates by the same user -> strictly at most 3 succeed
        var pool = Executors.newFixedThreadPool(6);
        CountDownLatch ready = new CountDownLatch(6);
        CountDownLatch go = new CountDownLatch(1);
        List<String> createdIds = Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 6; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        var resp = controller.create(new CreateCodeSessionRequest(
                                "ver-pub", null, "x = 1 + 2\nprint(x)", "python"));
                        createdIds.add(resp.data().sessionId());
                    } catch (BusinessException ex) {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.SANDBOX_CAPACITY_FULL);
                    } catch (InterruptedException ignored) {
                    }
                }));
            }
            ready.await();
            go.countDown();
            for (var f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(createdIds).hasSize(PythonSandboxController.MAX_SESSIONS_PER_USER);
        assertThat(controller.activeSessionCountForOwner(true, "stu-concurrent"))
                .isEqualTo(PythonSandboxController.MAX_SESSIONS_PER_USER);
        assertThat(controller.availableGlobalSlots())
                .isEqualTo(PythonSandboxController.MAX_GLOBAL_SESSIONS - PythonSandboxController.MAX_SESSIONS_PER_USER);

        // 3. Revoking course publication terminates existing student session on next command and returns quota
        published.set(false);
        String firstId = createdIds.get(0);
        assertThatThrownBy(() -> controller.command(firstId, new DebugCommandRequest(DebugCommandType.RUN, List.of())))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);
        assertThat(controller.activeSessionCountForOwner(true, "stu-concurrent"))
                .isEqualTo(PythonSandboxController.MAX_SESSIONS_PER_USER - 1);

        // 4. Shutdown releases remaining sessions cleanly without double-releasing permits
        controller.shutdown();
        controller.shutdown();
        assertThat(controller.activeSessionCountForOwner(true, "stu-concurrent")).isZero();
        assertThat(controller.availableGlobalSlots()).isEqualTo(PythonSandboxController.MAX_GLOBAL_SESSIONS);
    }
}
