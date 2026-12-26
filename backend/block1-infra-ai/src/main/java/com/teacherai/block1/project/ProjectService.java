package com.teacherai.block1.project;

import com.teacherai.block1.web.ActorContextHolder;
import com.teacherai.block1.web.TeacherContext;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.CreateProjectRequest;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.common.ProjectDTO;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 备课项目应用服务，同时作为 {@link ProjectOwnershipChecker} 契约实现对外提供跨模块只读归属校验。
 */
@Service
public class ProjectService implements ProjectOwnershipChecker {

    public static final String DEMO_PROJECT_ID = "proj-demo-001";

    private final SysProjectRepository projectRepository;

    public ProjectService(SysProjectRepository projectRepository) {
        this.projectRepository = projectRepository;
    }

    @Transactional
    public ProjectDTO createProject(CreateProjectRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()
                || req.subject() == null || req.subject().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "项目名称与学科不能为空");
        }
        String teacherId = TeacherContext.getTeacherId();
        Instant now = Instant.now();
        SysProjectEntity entity = new SysProjectEntity(
                IdGenerator.prefixed("proj-", 12),
                req.name().trim(),
                req.subject().trim(),
                teacherId,
                now,
                now
        );
        return toDto(projectRepository.save(entity));
    }

    @Transactional(readOnly = true)
    public List<ProjectDTO> listCurrentTeacherProjects() {
        String teacherId = TeacherContext.getTeacherId();
        return projectRepository.findByOwnerIdOrderByUpdatedAtDesc(teacherId)
                .stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    @Override
    public ProjectDTO requireOwnedProject(String projectId) {
        ActorContext actor = ActorContextHolder.get();
        if (actor != null && actor.isStudent()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "学生角色无权访问教师项目资源");
        }
        if (projectId == null || projectId.isBlank()) {
            throw new BusinessException(ErrorCode.PROJECT_NOT_FOUND, "项目 ID 不能为空");
        }
        SysProjectEntity entity = projectRepository.findById(projectId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PROJECT_NOT_FOUND, "项目不存在: " + projectId));
        String teacherId = TeacherContext.getTeacherId();
        if (!entity.getOwnerId().equals(teacherId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前教师无权访问该项目: " + projectId);
        }
        return toDto(entity);
    }

    @Transactional(readOnly = true)
    public List<String> listOwnedProjectIds() {
        String teacherId = TeacherContext.getTeacherId();
        return projectRepository.findByOwnerIdOrderByUpdatedAtDesc(teacherId)
                .stream()
                .map(SysProjectEntity::getId)
                .toList();
    }

    @Transactional(readOnly = true)
    @Override
    public boolean existsProject(String projectId) {
        return projectId != null && !projectId.isBlank() && projectRepository.existsById(projectId);
    }

    @Transactional
    public void deleteProject(String projectId) {
        requireOwnedProject(projectId);
        projectRepository.deleteById(projectId);
    }

    @Transactional
    void ensureDemoProject(String defaultTeacherId) {
        if (projectRepository.existsById(DEMO_PROJECT_ID)) {
            return;
        }
        Instant now = Instant.now();
        projectRepository.save(new SysProjectEntity(
                DEMO_PROJECT_ID,
                "数据结构与算法 - 链表专题（演示项目）",
                "计算机科学与技术",
                defaultTeacherId,
                now,
                now
        ));
    }

    @Override
    public Optional<ProjectDTO> findProjectById(String projectId) {
        if (projectId == null || projectId.isBlank()) {
            return Optional.empty();
        }
        return projectRepository.findById(projectId).map(this::toDto);
    }

    private ProjectDTO toDto(SysProjectEntity e) {
        return new ProjectDTO(
                e.getId(),
                e.getName(),
                e.getSubject(),
                e.getOwnerId(),
                e.getCreatedAt(),
                e.getUpdatedAt()
        );
    }
}
