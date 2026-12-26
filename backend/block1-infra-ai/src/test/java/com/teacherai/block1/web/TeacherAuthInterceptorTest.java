package com.teacherai.block1.web;

import com.teacherai.block1.ai.AiProperties;
import com.teacherai.block1.system.InfraProperties;
import com.teacherai.block1.system.MockFlagsProperties;
import com.teacherai.block1.system.StartupConfigValidator;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.UserRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TeacherAuthInterceptorTest {

    private static final String SIGNING_SECRET = "prod-signing-secret-at-least-32-chars!!";
    private static final String GATEWAY_SECRET = "gateway-shared-secret-at-least-24-chars!";

    @AfterEach
    void tearDown() {
        TeacherContext.clear();
        ActorContextHolder.clear();
    }

    private InfraProperties strictSignedProps() {
        InfraProperties props = new InfraProperties();
        props.setAuthMode("signed");
        props.setRequireAuthHeader(true);
        props.setAllowDemoFallback(false);
        props.setAuthSigningSecret(SIGNING_SECRET);
        props.setFanyaSigningSecret(SIGNING_SECRET);
        return props;
    }

    @Test
    void signedModeRejectsUnauthenticatedAndPlainClientHeadersWith401() {
        TeacherAuthInterceptor interceptor = new TeacherAuthInterceptor(strictSignedProps());

        MockHttpServletRequest noAuth = new MockHttpServletRequest("GET", "/api/projects");
        assertThatThrownBy(() -> interceptor.preHandle(noAuth, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        MockHttpServletRequest forgedTeacher = new MockHttpServletRequest("GET", "/api/projects");
        forgedTeacher.addHeader("X-Teacher-Id", "teacher-victim");
        forgedTeacher.addHeader("X-Role", "TEACHER");
        assertThatThrownBy(() -> interceptor.preHandle(forgedTeacher, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        MockHttpServletRequest forgedStudent = new MockHttpServletRequest("GET", "/api/student/courses");
        forgedStudent.addHeader("X-Student-Id", "stu-victim");
        forgedStudent.addHeader("X-Role", "STUDENT");
        assertThatThrownBy(() -> interceptor.preHandle(forgedStudent, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void signedBearerTokenAuthenticatesAndEnforcesStrictSubjectRoleAndExpiry() {
        TeacherAuthInterceptor interceptor = new TeacherAuthInterceptor(strictSignedProps());
        long exp = Instant.now().getEpochSecond() + 600;
        String teacherToken = SignedAuthTokenCodec.signToken(SIGNING_SECRET, "teacher-alice", UserRole.TEACHER, exp, null);
        String studentToken = SignedAuthTokenCodec.signToken(SIGNING_SECRET, "stu-bob", UserRole.STUDENT, exp, "course-1");

        // 1. Valid teacher token
        MockHttpServletRequest teacherReq = new MockHttpServletRequest("GET", "/api/projects");
        teacherReq.addHeader("Authorization", "Bearer " + teacherToken);
        assertThat(interceptor.preHandle(teacherReq, new MockHttpServletResponse(), new Object())).isTrue();
        ActorContext teacherActor = ActorContextHolder.get();
        assertThat(teacherActor.actorId()).isEqualTo("teacher-alice");
        assertThat(teacherActor.role()).isEqualTo(UserRole.TEACHER);
        assertThat(TeacherContext.getTeacherId()).isEqualTo("teacher-alice");

        // 2. SSE query ?token= uses the exact same cryptographic verification
        MockHttpServletRequest sseReq = new MockHttpServletRequest("GET", "/api/projects/p1/events");
        sseReq.addParameter("token", teacherToken);
        assertThat(interceptor.preHandle(sseReq, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(ActorContextHolder.get().actorId()).isEqualTo("teacher-alice");

        // 3. Teacher cannot access student learning endpoints (403)
        MockHttpServletRequest teacherToStudent = new MockHttpServletRequest("POST", "/api/learning/sessions");
        teacherToStudent.addHeader("Authorization", "Bearer " + teacherToken);
        assertThatThrownBy(() -> interceptor.preHandle(teacherToStudent, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        // 4. Student cannot access teacher endpoints (403)
        MockHttpServletRequest studentToTeacher = new MockHttpServletRequest("GET", "/api/projects");
        studentToTeacher.addHeader("Authorization", "Bearer " + studentToken);
        assertThatThrownBy(() -> interceptor.preHandle(studentToTeacher, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        // 5. Conflicting client header rejected (401)
        MockHttpServletRequest hijack = new MockHttpServletRequest("GET", "/api/student/courses");
        hijack.addHeader("Authorization", "Bearer " + studentToken);
        hijack.addHeader("X-Student-Id", "stu-other");
        assertThatThrownBy(() -> interceptor.preHandle(hijack, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        // 6. Expired token rejected (401)
        String expiredToken = SignedAuthTokenCodec.signToken(SIGNING_SECRET, "teacher-alice", UserRole.TEACHER,
                Instant.now().getEpochSecond() - 30, null);
        MockHttpServletRequest expiredReq = new MockHttpServletRequest("GET", "/api/projects");
        expiredReq.addHeader("Authorization", "Bearer " + expiredToken);
        assertThatThrownBy(() -> interceptor.preHandle(expiredReq, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void fanyaSignatureStrictlyBindsSubjectAndRoleEvenInDemoMode() {
        InfraProperties demoWithFanya = new InfraProperties();
        demoWithFanya.setAuthMode("demo");
        demoWithFanya.setRequireAuthHeader(false);
        demoWithFanya.setFanyaSigningSecret(SIGNING_SECRET);
        TeacherAuthInterceptor interceptor = new TeacherAuthInterceptor(demoWithFanya);

        long ts = Instant.now().getEpochSecond();
        String sig = SignedAuthTokenCodec.signFanya(SIGNING_SECRET, "fanya-stu-01", "STUDENT", "c-100", ts);

        // Valid Fanya student request binds studentId = fanya-stu-01
        MockHttpServletRequest okReq = new MockHttpServletRequest("GET", "/api/student/courses");
        okReq.addHeader("X-Fanya-User-Id", "fanya-stu-01");
        okReq.addHeader("X-Fanya-Role", "STUDENT");
        okReq.addHeader("X-Fanya-Course-Id", "c-100");
        okReq.addHeader("X-Fanya-Timestamp", Long.toString(ts));
        okReq.addHeader("X-Fanya-Signature", sig);
        assertThat(interceptor.preHandle(okReq, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(ActorContextHolder.get().studentId()).isEqualTo("fanya-stu-01");

        // Attempt to impersonate another student while reusing valid Fanya signature -> rejected
        MockHttpServletRequest spoofReq = new MockHttpServletRequest("GET", "/api/student/courses");
        spoofReq.addHeader("X-Fanya-User-Id", "fanya-stu-01");
        spoofReq.addHeader("X-Fanya-Role", "STUDENT");
        spoofReq.addHeader("X-Fanya-Course-Id", "c-100");
        spoofReq.addHeader("X-Fanya-Timestamp", Long.toString(ts));
        spoofReq.addHeader("X-Fanya-Signature", sig);
        spoofReq.addHeader("X-Student-Id", "stu-victim-99");
        assertThatThrownBy(() -> interceptor.preHandle(spoofReq, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void trustedGatewayModeBlocksDirectBypassAndAcceptsVerifiedProxy() {
        InfraProperties props = new InfraProperties();
        props.setAuthMode("trusted-gateway");
        props.setRequireAuthHeader(true);
        props.setAllowDemoFallback(false);
        props.setTrustedGatewaySecret(GATEWAY_SECRET);
        props.setTrustedGatewayIps(List.of("127.0.0.1"));
        TeacherAuthInterceptor interceptor = new TeacherAuthInterceptor(props);

        MockHttpServletRequest directBypass = new MockHttpServletRequest("GET", "/api/projects");
        directBypass.setRemoteAddr("127.0.0.1");
        directBypass.addHeader("X-Auth-User", "teacher-gw");
        directBypass.addHeader("X-Auth-Role", "TEACHER");
        assertThatThrownBy(() -> interceptor.preHandle(directBypass, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        MockHttpServletRequest badIp = new MockHttpServletRequest("GET", "/api/projects");
        badIp.setRemoteAddr("10.0.0.99");
        badIp.addHeader("X-Gateway-Auth", GATEWAY_SECRET);
        badIp.addHeader("X-Auth-User", "teacher-gw");
        badIp.addHeader("X-Auth-Role", "TEACHER");
        assertThatThrownBy(() -> interceptor.preHandle(badIp, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        MockHttpServletRequest validGw = new MockHttpServletRequest("GET", "/api/projects");
        validGw.setRemoteAddr("127.0.0.1");
        validGw.addHeader("X-Gateway-Auth", GATEWAY_SECRET);
        validGw.addHeader("X-Auth-User", "teacher-gw");
        validGw.addHeader("X-Auth-Role", "TEACHER");
        assertThat(interceptor.preHandle(validGw, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(ActorContextHolder.get().teacherId()).isEqualTo("teacher-gw");

        // Async completion clears thread locals
        interceptor.afterConcurrentHandlingStarted(validGw, new MockHttpServletResponse(), new Object());
        assertThat(ActorContextHolder.get()).isNull();

        // P0-02: trusted-gateway MUST reject missing X-Auth-User even if X-Teacher-Id is supplied
        MockHttpServletRequest missingGwUser = new MockHttpServletRequest("GET", "/api/projects");
        missingGwUser.setRemoteAddr("127.0.0.1");
        missingGwUser.addHeader("X-Gateway-Auth", GATEWAY_SECRET);
        missingGwUser.addHeader("X-Auth-Role", "TEACHER");
        missingGwUser.addHeader("X-Teacher-Id", "client-forged-teacher");
        assertThatThrownBy(() -> interceptor.preHandle(missingGwUser, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        // P0-02: trusted-gateway MUST reject missing X-Auth-Role even if X-Role is supplied
        MockHttpServletRequest missingGwRole = new MockHttpServletRequest("GET", "/api/projects");
        missingGwRole.setRemoteAddr("127.0.0.1");
        missingGwRole.addHeader("X-Gateway-Auth", GATEWAY_SECRET);
        missingGwRole.addHeader("X-Auth-User", "teacher-gw");
        missingGwRole.addHeader("X-Role", "TEACHER");
        assertThatThrownBy(() -> interceptor.preHandle(missingGwRole, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        // P0-02: signed Bearer token MUST NOT bypass trusted-gateway mode when X-Gateway-Auth is absent
        props.setAuthSigningSecret(SIGNING_SECRET);
        String signedTeacherToken = SignedAuthTokenCodec.signToken(SIGNING_SECRET, "teacher-signed", UserRole.TEACHER,
                Instant.now().getEpochSecond() + 300, null);
        MockHttpServletRequest bypassViaSigned = new MockHttpServletRequest("GET", "/api/projects");
        bypassViaSigned.setRemoteAddr("127.0.0.1");
        bypassViaSigned.addHeader("Authorization", "Bearer " + signedTeacherToken);
        assertThatThrownBy(() -> interceptor.preHandle(bypassViaSigned, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        // P0-02: trusted-gateway with conflicting signed token subject -> rejected 401
        MockHttpServletRequest conflictWithSigned = new MockHttpServletRequest("GET", "/api/projects");
        conflictWithSigned.setRemoteAddr("127.0.0.1");
        conflictWithSigned.addHeader("X-Gateway-Auth", GATEWAY_SECRET);
        conflictWithSigned.addHeader("X-Auth-User", "teacher-gw");
        conflictWithSigned.addHeader("X-Auth-Role", "TEACHER");
        conflictWithSigned.addHeader("Authorization", "Bearer " + signedTeacherToken);
        assertThatThrownBy(() -> interceptor.preHandle(conflictWithSigned, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        // P0-02: trusted-gateway student SSE endpoint works with valid gateway headers, and cannot access teacher path
        MockHttpServletRequest gwStudentSse = new MockHttpServletRequest("GET", "/api/code-sessions/s1/events");
        gwStudentSse.setRemoteAddr("127.0.0.1");
        gwStudentSse.addHeader("X-Gateway-Auth", GATEWAY_SECRET);
        gwStudentSse.addHeader("X-Auth-User", "stu-gw-1");
        gwStudentSse.addHeader("X-Auth-Role", "STUDENT");
        assertThat(interceptor.preHandle(gwStudentSse, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(ActorContextHolder.get().studentId()).isEqualTo("stu-gw-1");
        assertThat(ActorContextHolder.get().role()).isEqualTo(UserRole.STUDENT);

        MockHttpServletRequest gwStudentToTeacher = new MockHttpServletRequest("GET", "/api/projects");
        gwStudentToTeacher.setRemoteAddr("127.0.0.1");
        gwStudentToTeacher.addHeader("X-Gateway-Auth", GATEWAY_SECRET);
        gwStudentToTeacher.addHeader("X-Auth-User", "stu-gw-1");
        gwStudentToTeacher.addHeader("X-Auth-Role", "STUDENT");
        assertThatThrownBy(() -> interceptor.preHandle(gwStudentToTeacher, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    void startupConfigValidatorEnforcesProdAuthMockFlagsAndDatasourceRules() {
        MockEnvironment prodEnv = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:mysql://127.0.0.1:3306/teacher_ai");
        prodEnv.setActiveProfiles("prod");

        AiProperties ai = new AiProperties();
        ai.setMock(false);
        ai.setApiKey("sk-live-real-looking-key-1234567890");

        MockFlagsProperties flags = new MockFlagsProperties();
        flags.setBlock1Ai(false);
        flags.setBlock2Rag(false);
        flags.setBlock3Chat(false);
        flags.setBlock4Lesson(false);
        flags.setBlock4Code(false);
        flags.setBlock5Runtime(false);

        InfraProperties infra = strictSignedProps();
        infra.setSeedDemoProject(false);

        // 1. Valid prod passes
        assertThatCode(() -> new StartupConfigValidator(prodEnv, ai, infra, flags)
                .run(new DefaultApplicationArguments())).doesNotThrowAnyException();

        // 2. Reserved block4Code=true in prod is rejected
        flags.setBlock4Code(true);
        assertThatThrownBy(() -> new StartupConfigValidator(prodEnv, ai, infra, flags)
                .run(new DefaultApplicationArguments()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("block4-code");
        flags.setBlock4Code(false);

        // 3. Missing signing secret in signed mode is rejected
        infra.setAuthSigningSecret("");
        infra.setFanyaSigningSecret("");
        assertThatThrownBy(() -> new StartupConfigValidator(prodEnv, ai, infra, flags)
                .run(new DefaultApplicationArguments()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUTH_SIGNING_SECRET");

        // 4. Placeholder AI key is rejected
        infra.setAuthSigningSecret(SIGNING_SECRET);
        ai.setApiKey("sk-your-deepseek-key");
        assertThatThrownBy(() -> new StartupConfigValidator(prodEnv, ai, infra, flags)
                .run(new DefaultApplicationArguments()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AI_API_KEY");
    }
}
