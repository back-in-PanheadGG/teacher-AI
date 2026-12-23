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
    private int sseMaxConnections = 200;
    private long sseTimeoutMs = 1_800_000L;
    private long sseHeartbeatIntervalMs = 25_000L;
    private String storageRoot = "../storage";
    private boolean seedDemoProject = true;
    private String defaultStudentId = "student-demo-01";
    private List<String> corsAllowedOrigins = new ArrayList<>(List.of("http://localhost:*", "http://127.0.0.1:*"));
    private String fanyaSigningSecret = "";
    private long fanyaSignatureMaxSkewSeconds = 300L;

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
