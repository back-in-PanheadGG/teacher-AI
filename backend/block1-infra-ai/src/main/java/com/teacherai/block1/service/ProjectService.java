package com.teacherai.block1.service;

import com.teacherai.block1.config.InfraProperties;
import com.teacherai.block1.config.TeacherContext;
import com.teacherai.block1.repository.SysProjectRepository;
import com.teacherai.block1.repository.entity.SysProjectEntity;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.CreateProjectRequest;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.ProjectDTO;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ProjectService implements ProjectOwnershipChecker {

    private static final Logger log = LoggerFactory.getLogger(ProjectService.class);
    public static final String DEMO_PROJECT_ID = "proj-demo-001";

    private final SysProjectRepository projectRepository;
    private final InfraProperties infraProperties;

    public ProjectService(SysProjectRepository projectRepository, InfraProperties infraProperties) {
        this.projectRepository = projectRepository;
        this.infraProperties = infraProperties;
    }

    @PostConstruct
    public void seedDemoProjectIfEnabled() {
        if (!infraProperties.isSeedDemoProject()) {
            return;
        }
        if (!projectRepository.existsById(DEMO_PROJECT_ID)) {
            Instant now = Instant.now();
            SysProjectEntity demo = new SysProjectEntity(
                    DEMO_PROJECT_ID,
                    "数据结构与算法 - 链表专题（演示项目）",
                    "计算机科学与技术",
                    infraProperties.getDefaultTeacherId(),
                    now,
                    now
            );
            projectRepository.save(demo);
            log.info("Initialized default demo project: {}", DEMO_PROJECT_ID);
        }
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
                "proj-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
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
        SysProjectEntity entity = projectRepository.findById(projectId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PROJECT_NOT_FOUND, "项目不存在: " + projectId));
        String teacherId = TeacherContext.getTeacherId();
        if (!entity.getOwnerId().equals(teacherId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前教师无权访问该项目: " + projectId);
        }
        return toDto(entity);
    }

    @Transactional(readOnly = true)
    @Override
    public boolean existsProject(String projectId) {
        return projectId != null && projectRepository.existsById(projectId);
    }

    @Transactional
    public void deleteProject(String projectId) {
        requireOwnedProject(projectId);
        projectRepository.deleteById(projectId);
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
