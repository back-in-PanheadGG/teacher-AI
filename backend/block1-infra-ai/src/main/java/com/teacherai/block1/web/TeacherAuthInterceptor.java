package com.teacherai.block1.web;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.TeacherRequest;
import com.teacherai.contract.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 轻量级教师身份解析拦截器：
 * 按优先级读取 {@code X-Teacher-Id}、{@code Authorization: Bearer <teacherId>}
 * 或 SSE 场景查询参数 {@code ?teacherId=...}；
 * 未传时默认回退演示教师账号（开启 {@code app.infra.require-auth-header=true} 时返回 40101）。
 */
@Component
public class TeacherAuthInterceptor implements HandlerInterceptor {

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
        if (teacherId == null || teacherId.isBlank()) {
            if (infraProperties.isRequireAuthHeader()) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少教师身份请求头 X-Teacher-Id 或 Authorization");
            }
            teacherId = infraProperties.getDefaultTeacherId();
        }
        TeacherContext.setTeacherId(teacherId.trim());
        request.setAttribute(TeacherRequest.ID, teacherId.trim());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        TeacherContext.clear();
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
