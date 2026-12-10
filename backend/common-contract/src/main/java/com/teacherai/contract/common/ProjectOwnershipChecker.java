package com.teacherai.contract.common;

/**
 * 跨模块只读项目归属校验接口，由 block1-infra-ai 实现。
 */
public interface ProjectOwnershipChecker {

    /**
     * 校验项目是否存在且归属当前教师上下文；不满足时抛出 40401 或 40300 BusinessException。
     */
    ProjectDTO requireOwnedProject(String projectId);

    /**
     * 仅校验项目是否存在（不依赖 HTTP 请求线程上下文，适合后台异步线程使用）。
     */
    boolean existsProject(String projectId);
}
