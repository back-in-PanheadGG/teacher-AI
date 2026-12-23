package com.teacherai.block1.web;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.UserRole;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

/**
 * 轻量级教师身份解析拦截器：
 * 按优先级读取 {@code X-Teacher-Id}、{@code Authorization: Bearer <teacherId>}
 * 或 SSE 场景查询参数 {@code ?teacherId=...}；
 * 未传时默认回退演示教师账号（开启 {@code app.infra.require-auth-header=true} 时返回 40101）。
 */
@Component
public class TeacherAuthInterceptor implements AsyncHandlerInterceptor {

    public static final String HEADER_TEACHER_ID = "X-Teacher-Id";

    private final InfraProperties infraProperties;

    public TeacherAuthInterceptor(InfraProperties infraProperties) {
        this.infraProperties = infraProperties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String teacherId = extractTeacherId(request);
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean studentPath = path.startsWith("/api/student/") || path.startsWith("/api/learning/");
        boolean studentAllowedPath = studentPath || path.startsWith("/api/tts/")
                || path.startsWith("/api/code-sessions") || path.startsWith("/api/fanya/")
                || path.equals("/api/audio/transcribe") || path.equals("/api/system/info");
        String fanyaRole = first(request.getHeader("X-Fanya-Role"));
        String rawRole = first(request.getHeader("X-Role"), request.getParameter("role"), fanyaRole);
        UserRole role = rawRole == null && studentPath ? UserRole.STUDENT : UserRole.fromHeader(rawRole);
        String studentId = first(request.getHeader("X-Student-Id"), request.getParameter("studentId"));
        String userId = first(request.getHeader("X-Fanya-User-Id"), request.getParameter("fanyaUserId"));
        String courseId = first(request.getHeader("X-Fanya-Course-Id"), request.getParameter("fanyaCourseId"));
        String embed = first(request.getHeader("X-Fanya-Embed"), request.getParameter("embed"));
        boolean embedded = "fanya".equalsIgnoreCase(embed) || "true".equalsIgnoreCase(embed) || "1".equals(embed);

        String secret = infraProperties.getFanyaSigningSecret();
        if (userId != null && secret != null && !secret.isBlank()) {
            String signedRole = first(fanyaRole, rawRole, role.name());
            if (UserRole.fromHeader(signedRole) != role || !validSignature(request, secret, userId, signedRole, courseId)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "泛雅身份签名无效");
            }
        }
        boolean student = role == UserRole.STUDENT;
        if (student && studentId == null) {
            studentId = userId;
        }
        if (teacherId == null || teacherId.isBlank()) {
            if (infraProperties.isRequireAuthHeader() && !(studentAllowedPath && student && studentId != null)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少教师身份请求头 X-Teacher-Id 或 Authorization");
            }
            teacherId = infraProperties.getDefaultTeacherId();
        }
        if (student && studentId == null) {
            studentId = infraProperties.getDefaultStudentId();
        }
        teacherId = teacherId.trim();
        TeacherContext.setTeacherId(teacherId);
        ActorContextHolder.set(new ActorContext(student ? studentId : teacherId, role, teacherId,
                studentId, userId, courseId, embedded));
        return true;
    }

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private boolean validSignature(HttpServletRequest request, String secret, String userId, String role, String courseId) {
        String timestamp = request.getHeader("X-Fanya-Timestamp");
        String signature = request.getHeader("X-Fanya-Signature");
        if (timestamp == null || signature == null || signature.length() != 64
                || userId.contains("|") || role.contains("|") || (courseId != null && courseId.contains("|"))) {
            return false;
        }
        try {
            long seconds = Long.parseLong(timestamp);
            if (seconds < 0 || Math.abs(Instant.now().getEpochSecond() - seconds) > infraProperties.getFanyaSignatureMaxSkewSeconds()) {
                return false;
            }
            String payload = String.join("|", userId, role, courseId == null ? "" : courseId, timestamp);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(expected, HexFormat.of().parseHex(signature));
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            return false;
        }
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

    private String extractTeacherId(HttpServletRequest request) {
        String headerId = request.getHeader(HEADER_TEACHER_ID);
        if (headerId != null && !headerId.isBlank()) {
            return headerId;
        }
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String token = auth.substring(7).trim();
            if (!token.isBlank()) {
                return token;
            }
        }
        // 浏览器原生 EventSource 无法附带自定义请求头，允许通过查询参数传递 teacherId
        String queryTeacherId = request.getParameter("teacherId");
        if (queryTeacherId != null && !queryTeacherId.isBlank()) {
            return queryTeacherId;
        }
        return null;
    }
}
