package com.teacherai.block1.system;

import com.teacherai.block1.web.TeacherContext;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 区块 1 基础设施配置参数（前缀 {@code app.infra}）。
 */
@ConfigurationProperties(prefix = "app.infra")
public class InfraProperties {

    private String defaultTeacherId = TeacherContext.DEFAULT_TEACHER_ID;
    private boolean requireAuthHeader = false;
    /**
     * 身份认证模式：
     * - {@code demo}：仅限开发/本地演示环境，允许使用客户端请求头或演示默认账号；
     * - {@code signed}：正式生产默认模式，强制验证服务端签名令牌（Bearer v1.*）或泛雅 HMAC-SHA256 签名；
     * - {@code trusted-gateway}：可信网关代理模式，强制验证网关共享密钥（X-Gateway-Auth）与可选来源 IP 白名单。
     */
    private String authMode = "demo";
    private String authSigningSecret = "";
    private String trustedGatewaySecret = "";
    private List<String> trustedGatewayIps = new ArrayList<>();
    private boolean allowDemoFallback = true;
    private int sseMaxConnections = 200;
    private long sseTimeoutMs = 1_800_000L;
    private long sseHeartbeatIntervalMs = 25_000L;
    private String storageRoot = "../storage";
    private boolean seedDemoProject = true;
    private String defaultStudentId = "student-demo-01";
    private List<String> corsAllowedOrigins = new ArrayList<>(List.of("http://localhost:*", "http://127.0.0.1:*"));
    private String fanyaSigningSecret = "";
    private long fanyaSignatureMaxSkewSeconds = 300L;

    public String getAuthMode() {
        return authMode;
    }

    public void setAuthMode(String authMode) {
        this.authMode = authMode;
    }

    public String getAuthSigningSecret() {
        return authSigningSecret;
    }

    public void setAuthSigningSecret(String authSigningSecret) {
        this.authSigningSecret = authSigningSecret;
    }

    public String getTrustedGatewaySecret() {
        return trustedGatewaySecret;
    }

    public void setTrustedGatewaySecret(String trustedGatewaySecret) {
        this.trustedGatewaySecret = trustedGatewaySecret;
    }

    public List<String> getTrustedGatewayIps() {
        return trustedGatewayIps;
    }

    public void setTrustedGatewayIps(List<String> trustedGatewayIps) {
        this.trustedGatewayIps = trustedGatewayIps;
    }

    public boolean isAllowDemoFallback() {
        return allowDemoFallback;
    }

    public void setAllowDemoFallback(boolean allowDemoFallback) {
        this.allowDemoFallback = allowDemoFallback;
    }

    public String effectiveSigningSecret() {
        if (authSigningSecret != null && !authSigningSecret.isBlank()) {
            return authSigningSecret.trim();
        }
        if (fanyaSigningSecret != null && !fanyaSigningSecret.isBlank()) {
            return fanyaSigningSecret.trim();
        }
        return "";
    }

    public boolean isStrictAuthEnforced() {
        String mode = authMode == null ? "demo" : authMode.trim().toLowerCase();
        return requireAuthHeader || !allowDemoFallback || "signed".equals(mode) || "trusted-gateway".equals(mode);
    }

    public String getDefaultStudentId() {
        return defaultStudentId;
    }

    public void setDefaultStudentId(String defaultStudentId) {
        this.defaultStudentId = defaultStudentId;
    }

    public List<String> getCorsAllowedOrigins() {
        return corsAllowedOrigins;
    }

    public void setCorsAllowedOrigins(List<String> corsAllowedOrigins) {
        this.corsAllowedOrigins = corsAllowedOrigins;
    }

    public String getFanyaSigningSecret() {
        return fanyaSigningSecret;
    }

    public void setFanyaSigningSecret(String fanyaSigningSecret) {
        this.fanyaSigningSecret = fanyaSigningSecret;
    }

    public long getFanyaSignatureMaxSkewSeconds() {
        return fanyaSignatureMaxSkewSeconds;
    }

    public void setFanyaSignatureMaxSkewSeconds(long fanyaSignatureMaxSkewSeconds) {
        this.fanyaSignatureMaxSkewSeconds = fanyaSignatureMaxSkewSeconds;
    }

    public String getDefaultTeacherId() {
        return defaultTeacherId;
    }

    public void setDefaultTeacherId(String defaultTeacherId) {
        this.defaultTeacherId = defaultTeacherId;
    }

    public boolean isRequireAuthHeader() {
        return requireAuthHeader;
    }

    public void setRequireAuthHeader(boolean requireAuthHeader) {
        this.requireAuthHeader = requireAuthHeader;
    }

    public int getSseMaxConnections() {
        return sseMaxConnections;
    }

    public void setSseMaxConnections(int sseMaxConnections) {
        this.sseMaxConnections = sseMaxConnections;
    }

    public long getSseTimeoutMs() {
        return sseTimeoutMs;
    }

    public void setSseTimeoutMs(long sseTimeoutMs) {
        this.sseTimeoutMs = sseTimeoutMs;
    }

    public long getSseHeartbeatIntervalMs() {
        return sseHeartbeatIntervalMs;
    }

    public void setSseHeartbeatIntervalMs(long sseHeartbeatIntervalMs) {
        this.sseHeartbeatIntervalMs = sseHeartbeatIntervalMs;
    }

    public String getStorageRoot() {
        return storageRoot;
    }

    public void setStorageRoot(String storageRoot) {
        this.storageRoot = storageRoot;
    }

    public boolean isSeedDemoProject() {
        return seedDemoProject;
    }

    public void setSeedDemoProject(boolean seedDemoProject) {
        this.seedDemoProject = seedDemoProject;
    }
}
