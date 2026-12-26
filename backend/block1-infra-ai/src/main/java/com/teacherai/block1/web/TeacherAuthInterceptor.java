package com.teacherai.block1.web;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.UserRole;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 统一身份认证与角色隔离拦截器（同时覆盖普通 HTTP 与 SSE 异步请求）：
 * <ul>
 *     <li><b>生产可信模式（{@code signed} / {@code trusted-gateway} / {@code require-auth-header=true}）</b>：
 *         强制通过 HMAC-SHA256 签名令牌（Bearer {@code v1.*} / SSE {@code ?token=...}）、泛雅 HMAC-SHA256 签名或可信网关共享密钥确认身份；
 *         禁止客户端自行声明用户 ID/角色，禁止演示默认账号回退，任何身份来源冲突一律拒绝。</li>
 *     <li><b>本地开发演示模式（{@code demo} 且 {@code require-auth-header=false}）</b>：
 *         兼容现有演示请求头与默认演示账号；若携带泛雅签名或签名令牌，仍严格验签并将签名主体与最终 {@link ActorContext} 强制绑定。</li>
 * </ul>
 */
@Component
public class TeacherAuthInterceptor implements AsyncHandlerInterceptor {

    public static final String HEADER_TEACHER_ID = "X-Teacher-Id";
    public static final String HEADER_STUDENT_ID = "X-Student-Id";
    public static final String HEADER_ROLE = "X-Role";
    public static final String HEADER_GATEWAY_AUTH = "X-Gateway-Auth";
    public static final String HEADER_GATEWAY_USER = "X-Auth-User";
    public static final String HEADER_GATEWAY_ROLE = "X-Auth-Role";

    private final InfraProperties infraProperties;

    public TeacherAuthInterceptor(InfraProperties infraProperties) {
        this.infraProperties = infraProperties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        clearContexts();
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean publicPath = path.equals("/api/system/health");
        if (publicPath) {
            return true;
        }

        boolean studentOnlyPath = path.startsWith("/api/student/") || path.startsWith("/api/learning/");
        boolean studentAllowedPath = studentOnlyPath || path.startsWith("/api/tts/")
                || path.startsWith("/api/code-sessions") || path.startsWith("/api/fanya/")
                || path.startsWith("/api/audio/") || path.equals("/api/system/info");

        String headerTeacherId = clean(request.getHeader(HEADER_TEACHER_ID));
        String queryTeacherId = clean(request.getParameter("teacherId"));
        String headerStudentId = clean(request.getHeader(HEADER_STUDENT_ID));
        String queryStudentId = clean(request.getParameter("studentId"));
        String bearerToken = extractBearerOrQueryToken(request);
        String headerRoleRaw = clean(request.getHeader(HEADER_ROLE));
        String queryRoleRaw = clean(request.getParameter("role"));
        String fanyaRoleRaw = first(request.getHeader("X-Fanya-Role"), request.getParameter("fanyaRole"));
        String fanyaUserId = first(request.getHeader("X-Fanya-User-Id"), request.getParameter("fanyaUserId"));
        String fanyaCourseId = first(request.getHeader("X-Fanya-Course-Id"), request.getParameter("fanyaCourseId"));
        String fanyaTimestamp = first(request.getHeader("X-Fanya-Timestamp"), request.getParameter("fanyaTimestamp"));
        String fanyaSignature = first(request.getHeader("X-Fanya-Signature"), request.getParameter("fanyaSignature"));
        String embed = first(request.getHeader("X-Fanya-Embed"), request.getParameter("embed"));
        boolean embedded = "fanya".equalsIgnoreCase(embed) || "true".equalsIgnoreCase(embed) || "1".equals(embed);

        // 1. 跨来源声明一致性检查（所有模式均拒绝明显伪造/冲突头）
        String declaredTeacherId = resolveSingleValue(headerTeacherId, queryTeacherId, "教师身份来源冲突");
        String declaredStudentId = resolveSingleValue(headerStudentId, queryStudentId, "学生身份来源冲突");
        UserRole declaredHeaderRole = parseOptionalRole(headerRoleRaw, "非法的 X-Role 请求头");
        UserRole declaredQueryRole = parseOptionalRole(queryRoleRaw, "非法的 role 查询参数");
        UserRole declaredFanyaRole = parseOptionalRole(fanyaRoleRaw, "非法的 X-Fanya-Role 声明");
        UserRole declaredRole = mergeDeclaredRoles(declaredHeaderRole, declaredQueryRole, declaredFanyaRole);

        if (declaredTeacherId != null && declaredStudentId != null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "同时携带教师与学生身份标识，存在身份冲突");
        }
        if (declaredRole == UserRole.STUDENT && declaredTeacherId != null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "学生角色不得携带教师身份标识");
        }
        if (declaredRole == UserRole.TEACHER && declaredStudentId != null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "教师角色不得携带学生身份标识");
        }

        String authMode = normalizeAuthMode(infraProperties.getAuthMode());
        boolean strictMode = infraProperties.isStrictAuthEnforced();

        // 2. 按认证模式明确分流：trusted-gateway 必须先过可信网关校验，绝不允许其他凭据绕过网关边界
        if ("trusted-gateway".equals(authMode)) {
            return authenticateTrustedGateway(request, declaredRole, declaredTeacherId, declaredStudentId,
                    bearerToken, fanyaUserId, fanyaRoleRaw, fanyaCourseId, fanyaTimestamp, fanyaSignature,
                    embedded, studentAllowedPath, studentOnlyPath);
        }

        // 3. 验证泛雅签名与/或签名 Bearer 令牌
        long now = Instant.now().getEpochSecond();
        String fanyaSecret = clean(infraProperties.getFanyaSigningSecret());
        String tokenSecret = clean(infraProperties.effectiveSigningSecret());

        boolean hasFanyaSignaturePayload = fanyaSignature != null || fanyaTimestamp != null;
        boolean mustVerifyFanya = hasFanyaSignaturePayload || (fanyaUserId != null && fanyaSecret != null);
        SignedAuthTokenCodec.VerifiedIdentity fanyaVerified = null;
        if (mustVerifyFanya) {
            if (fanyaSecret == null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "服务端未配置泛雅签名密钥，无法验证泛雅身份签名");
            }
            String roleToVerify = fanyaRoleRaw != null ? fanyaRoleRaw : first(headerRoleRaw, queryRoleRaw);
            if (roleToVerify == null && studentOnlyPath) {
                roleToVerify = UserRole.STUDENT.name();
            }
            fanyaVerified = SignedAuthTokenCodec.verifyFanya(
                    fanyaSecret,
                    fanyaUserId,
                    roleToVerify,
                    fanyaCourseId,
                    fanyaTimestamp,
                    fanyaSignature,
                    now,
                    infraProperties.getFanyaSignatureMaxSkewSeconds()
            ).orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED, "泛雅身份签名无效或已过期"));
        }

        SignedAuthTokenCodec.VerifiedIdentity tokenVerified = null;
        boolean isSignedBearer = bearerToken != null && bearerToken.startsWith(SignedAuthTokenCodec.TOKEN_PREFIX);
        if (isSignedBearer) {
            if (tokenSecret == null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "服务端未配置可信身份签名密钥");
            }
            tokenVerified = SignedAuthTokenCodec.verifyToken(tokenSecret, bearerToken, now)
                    .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED, "身份令牌无效或已过期"));
        }

        SignedAuthTokenCodec.VerifiedIdentity trustedIdentity = mergeVerifiedIdentities(fanyaVerified, tokenVerified);

        // 若已通过签名验证，任何客户端额外声明的 ID/角色/课程上下文必须与签名主体完全一致
        if (trustedIdentity != null) {
            assertDeclaredMatchesVerified(trustedIdentity, declaredRole, declaredTeacherId, declaredStudentId,
                    isSignedBearer ? null : bearerToken, fanyaUserId, fanyaCourseId);
            String resolvedCourseId = first(trustedIdentity.courseId(), fanyaCourseId);
            return bindAndAuthorize(trustedIdentity.userId(), trustedIdentity.role(),
                    fanyaVerified != null ? fanyaVerified.userId() : fanyaUserId,
                    resolvedCourseId, embedded, studentAllowedPath, studentOnlyPath);
        }

        // 4. 严格/生产签名模式（禁止裸客户端头与默认演示账号）
        if (strictMode || !"demo".equals(authMode)) {
            if (!"signed".equals(authMode) && !"demo".equals(authMode)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "不支持的认证模式配置: " + authMode);
            }
            if (tokenSecret == null && fanyaSecret == null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "生产认证未配置签名密钥，拒绝未认证请求");
            }
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少有效的可信身份凭证（需提供签名令牌或泛雅有效签名）");
        }

        // 5. 开发演示模式（仅 authMode=demo && requireAuthHeader=false && allowDemoFallback=true）
        UserRole effectiveRole = declaredRole != null
                ? declaredRole
                : (studentOnlyPath || declaredStudentId != null ? UserRole.STUDENT : UserRole.TEACHER);

        if (effectiveRole == UserRole.STUDENT) {
            String studentId = first(declaredStudentId, fanyaUserId, infraProperties.getDefaultStudentId());
            if (studentId == null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少学生身份标识");
            }
            return bindAndAuthorize(studentId, UserRole.STUDENT, fanyaUserId, fanyaCourseId, embedded,
                    studentAllowedPath, studentOnlyPath);
        }

        String rawBearerTeacher = isSignedBearer ? null : bearerToken;
        if (declaredTeacherId != null && rawBearerTeacher != null && !declaredTeacherId.equals(rawBearerTeacher)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "Authorization 与 X-Teacher-Id 身份冲突");
        }
        String teacherId = first(declaredTeacherId, rawBearerTeacher, fanyaUserId, infraProperties.getDefaultTeacherId());
        if (teacherId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少教师身份标识");
        }
        return bindAndAuthorize(teacherId, UserRole.TEACHER, fanyaUserId, fanyaCourseId, embedded,
                studentAllowedPath, studentOnlyPath);
    }

    private boolean authenticateTrustedGateway(HttpServletRequest request,
                                               UserRole declaredRole,
                                               String declaredTeacherId,
                                               String declaredStudentId,
                                               String bearerToken,
                                               String fanyaUserId,
                                               String fanyaRoleRaw,
                                               String fanyaCourseId,
                                               String fanyaTimestamp,
                                               String fanyaSignature,
                                               boolean embedded,
                                               boolean studentAllowedPath,
                                               boolean studentOnlyPath) {
        String expectedGatewaySecret = clean(infraProperties.getTrustedGatewaySecret());
        String providedGatewaySecret = clean(request.getHeader(HEADER_GATEWAY_AUTH));
        if (expectedGatewaySecret == null || providedGatewaySecret == null
                || !SignedAuthTokenCodec.constantTimeEquals(expectedGatewaySecret, providedGatewaySecret)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少有效可信网关鉴权凭据，禁止绕过网关直连");
        }
        List<String> allowedIps = infraProperties.getTrustedGatewayIps();
        if (allowedIps != null && !allowedIps.isEmpty()) {
            String remoteAddr = request.getRemoteAddr();
            if (remoteAddr == null || allowedIps.stream().map(String::trim).noneMatch(remoteAddr::equals)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "请求来源不在可信网关白名单内");
            }
        }
        // trusted-gateway 必须由网关同时透传完整可信主体（X-Auth-User）和角色（X-Auth-Role），严禁回退至普通客户端头/查询参数补齐
        String gwUser = clean(request.getHeader(HEADER_GATEWAY_USER));
        if (gwUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "可信网关未透传用户标识 X-Auth-User");
        }
        UserRole gwRole = parseOptionalRole(clean(request.getHeader(HEADER_GATEWAY_ROLE)), "非法的网关角色头 X-Auth-Role");
        if (gwRole == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "可信网关未透传明确的用户角色 X-Auth-Role");
        }
        if (declaredRole != null && gwRole != declaredRole) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关角色与客户端角色声明冲突");
        }
        if (gwRole == UserRole.TEACHER) {
            if (declaredStudentId != null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关教师主体不得携带学生标识");
            }
            if (declaredTeacherId != null && !gwUser.equals(declaredTeacherId)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关主体与教师标识冲突");
            }
        } else {
            if (declaredTeacherId != null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关学生主体不得携带教师标识");
            }
            if (declaredStudentId != null && !gwUser.equals(declaredStudentId)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关主体与学生标识冲突");
            }
        }
        if (fanyaUserId != null && !gwUser.equals(fanyaUserId)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关主体与泛雅用户标识冲突");
        }
        // 若同时附带了签名令牌或泛雅签名，必须验签且与网关主体一致，不得存在认证来源冲突
        long now = Instant.now().getEpochSecond();
        if (bearerToken != null) {
            if (bearerToken.startsWith(SignedAuthTokenCodec.TOKEN_PREFIX)) {
                String tokenSecret = clean(infraProperties.effectiveSigningSecret());
                if (tokenSecret == null) {
                    throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关模式下附带了签名令牌但未配置验签密钥");
                }
                SignedAuthTokenCodec.VerifiedIdentity verified = SignedAuthTokenCodec.verifyToken(tokenSecret, bearerToken, now)
                        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED, "附带的签名令牌无效或已过期"));
                if (!gwUser.equals(verified.userId()) || gwRole != verified.role()) {
                    throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关主体与签名令牌主体或角色冲突");
                }
                if (verified.courseId() != null && fanyaCourseId != null && !verified.courseId().equals(fanyaCourseId)) {
                    throw new BusinessException(ErrorCode.UNAUTHORIZED, "签名令牌课程上下文与泛雅课程标识冲突");
                }
            } else if (!gwUser.equals(bearerToken)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关主体与 Bearer 凭据冲突");
            }
        }
        if (fanyaSignature != null || fanyaTimestamp != null) {
            String fanyaSecret = clean(infraProperties.getFanyaSigningSecret());
            if (fanyaSecret == null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关模式下附带了泛雅签名但未配置泛雅签名密钥");
            }
            String roleToVerify = fanyaRoleRaw != null ? fanyaRoleRaw : gwRole.name();
            SignedAuthTokenCodec.VerifiedIdentity fanyaVerified = SignedAuthTokenCodec.verifyFanya(
                    fanyaSecret, fanyaUserId, roleToVerify, fanyaCourseId, fanyaTimestamp, fanyaSignature,
                    now, infraProperties.getFanyaSignatureMaxSkewSeconds()
            ).orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED, "附带的泛雅身份签名无效或已过期"));
            if (!gwUser.equals(fanyaVerified.userId()) || gwRole != fanyaVerified.role()) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "网关主体与泛雅签名主体或角色冲突");
            }
        }
        return bindAndAuthorize(gwUser, gwRole, fanyaUserId, fanyaCourseId, embedded,
                studentAllowedPath, studentOnlyPath);
    }

    private boolean bindAndAuthorize(String actorId,
                                     UserRole role,
                                     String fanyaUserId,
                                     String fanyaCourseId,
                                     boolean embedded,
                                     boolean studentAllowedPath,
                                     boolean studentOnlyPath) {
        if (role == UserRole.STUDENT) {
            if (!studentAllowedPath) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "学生角色无权访问教师端接口");
            }
            TeacherContext.clear();
            ActorContextHolder.set(new ActorContext(actorId, UserRole.STUDENT, null,
                    actorId, fanyaUserId, fanyaCourseId, embedded));
            return true;
        }
        if (studentOnlyPath) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "教师角色无权直接访问学生端学习与答疑接口");
        }
        TeacherContext.setTeacherId(actorId);
        ActorContextHolder.set(new ActorContext(actorId, UserRole.TEACHER, actorId,
                null, fanyaUserId, fanyaCourseId, embedded));
        return true;
    }

    private static SignedAuthTokenCodec.VerifiedIdentity mergeVerifiedIdentities(
            SignedAuthTokenCodec.VerifiedIdentity fanya,
            SignedAuthTokenCodec.VerifiedIdentity token) {
        if (fanya != null && token != null) {
            if (!fanya.userId().equals(token.userId()) || fanya.role() != token.role()) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "泛雅签名主体与令牌主体不一致");
            }
            if (fanya.courseId() != null && token.courseId() != null && !fanya.courseId().equals(token.courseId())) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "泛雅签名课程上下文与令牌课程上下文冲突");
            }
            return fanya;
        }
        return fanya != null ? fanya : token;
    }

    private static void assertDeclaredMatchesVerified(SignedAuthTokenCodec.VerifiedIdentity verified,
                                                      UserRole declaredRole,
                                                      String declaredTeacherId,
                                                      String declaredStudentId,
                                                      String rawBearer,
                                                      String fanyaUserId,
                                                      String fanyaCourseId) {
        if (declaredRole != null && declaredRole != verified.role()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "声明角色与可信签名角色不一致");
        }
        if (fanyaUserId != null && !fanyaUserId.equals(verified.userId())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "泛雅用户标识与可信签名主体不一致");
        }
        if (verified.courseId() != null && fanyaCourseId != null && !verified.courseId().equals(fanyaCourseId)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "泛雅课程上下文与可信签名课程上下文不一致");
        }
        if (verified.role() == UserRole.TEACHER) {
            if (declaredStudentId != null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "教师签名凭证不得携带学生身份头");
            }
            if (declaredTeacherId != null && !declaredTeacherId.equals(verified.userId())) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "声明教师标识与可信签名主体不一致");
            }
            if (rawBearer != null && !rawBearer.equals(verified.userId())) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "Bearer 凭据与可信签名主体不一致");
            }
        } else {
            if (declaredTeacherId != null || rawBearer != null) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "学生签名凭证不得携带教师身份头");
            }
            if (declaredStudentId != null && !declaredStudentId.equals(verified.userId())) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "声明学生标识与可信签名主体不一致");
            }
        }
    }

    private static String resolveSingleValue(String firstVal, String secondVal, String conflictMessage) {
        if (firstVal != null && secondVal != null && !firstVal.equals(secondVal)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, conflictMessage);
        }
        return firstVal != null ? firstVal : secondVal;
    }

    private static UserRole parseOptionalRole(String raw, String invalidMessage) {
        if (raw == null) {
            return null;
        }
        return SignedAuthTokenCodec.parseStrictRole(raw)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED, invalidMessage));
    }

    private static UserRole mergeDeclaredRoles(UserRole... roles) {
        UserRole resolved = null;
        for (UserRole role : roles) {
            if (role == null) {
                continue;
            }
            if (resolved != null && resolved != role) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "多个角色声明来源存在冲突");
            }
            resolved = role;
        }
        return resolved;
    }

    private static String normalizeAuthMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return "demo";
        }
        return mode.trim().toLowerCase();
    }

    private static String clean(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static String first(String... values) {
        for (String value : values) {
            String cleaned = clean(value);
            if (cleaned != null) {
                return cleaned;
            }
        }
        return null;
    }

    private static String extractBearerOrQueryToken(HttpServletRequest request) {
        String auth = request.getHeader("Authorization");
        String headerBearer = null;
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            headerBearer = clean(auth.substring(7));
        }
        String queryToken = clean(request.getParameter("token"));
        if (headerBearer != null && queryToken != null && !headerBearer.equals(queryToken)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "Authorization 与查询令牌来源冲突");
        }
        return headerBearer != null ? headerBearer : queryToken;
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response, Object handler) {
        clearContexts();
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        clearContexts();
    }

    private void clearContexts() {
        TeacherContext.clear();
        ActorContextHolder.clear();
    }
}
