package com.teacherai.block3.support;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.ProjectDTO;
import com.teacherai.contract.common.ProjectOwnershipChecker;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 项目归属桩：proj-test 存在；以 missing- 开头的项目一律 40401。 */
public class FakeProjectOwnershipChecker implements ProjectOwnershipChecker {

    private final Set<String> projects = ConcurrentHashMap.newKeySet();

    public FakeProjectOwnershipChecker() {
        reset();
    }

    public void reset() {
        projects.clear();
        projects.add("proj-test");
    }

    @Override
    public ProjectDTO requireOwnedProject(String projectId) {
        if (projectId == null || projectId.startsWith("missing-") || !projects.contains(projectId)) {
            throw new BusinessException(ErrorCode.PROJECT_NOT_FOUND, "项目不存在: " + projectId);
        }
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        return new ProjectDTO(projectId, "测试项目", "计算机", "teacher-test", now, now);
    }

    @Override
    public boolean existsProject(String projectId) {
        return projectId != null && projects.contains(projectId);
    }
}
