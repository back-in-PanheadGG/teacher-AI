package com.teacherai.block6.service;

import com.teacherai.block6.repository.LecturePublicationRepository;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class DemoPublicationInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoPublicationInitializer.class);
    private static final String PROJECT = "proj-demo-001";
    private final boolean enabled;
    private final LecturePublicationRepository publications;
    private final LessonSnapshotQueryService snapshots;
    private final ProjectOwnershipChecker projects;
    private final CourseLectureService lectures;
    private boolean waitingForProject;

    public DemoPublicationInitializer(@Value("${app.infra.seed-demo-project:true}") boolean enabled,
                                      LecturePublicationRepository publications, LessonSnapshotQueryService snapshots,
                                      ProjectOwnershipChecker projects, CourseLectureService lectures) {
        this.enabled = enabled;
        this.publications = publications;
        this.snapshots = snapshots;
        this.projects = projects;
        this.lectures = lectures;
    }

    @Override
    public void run(ApplicationArguments args) {
        publishIfEligible(true);
    }

    // 两个 ApplicationRunner 的执行顺序不固定，项目尚未创建时等全部启动任务结束再检查一次。
    @EventListener(ApplicationReadyEvent.class)
    public void afterRunners() {
        if (waitingForProject) {
            waitingForProject = false;
            publishIfEligible(false);
        }
    }

    private void publishIfEligible(boolean canDefer) {
        try {
            if (!enabled || publications.count() != 0) return;
            var latest = snapshots.findLatestVersionSnapshot(PROJECT);
            if (latest.isEmpty()) return;
            if (canDefer && !projects.existsProject(PROJECT)) {
                waitingForProject = true;
                return;
            }
            if (!"teacher-demo-01".equals(projects.requireOwnedProject(PROJECT).ownerId())) return;
            // 省略 scriptId，由发布服务在同一事务中生成脚本并发布。
            lectures.publishCourse(new CourseLectureService.PublishCourseRequest(
                    PROJECT, latest.get().versionId(), null, null, null, null));
        } catch (Exception ex) {
            log.warn("Could not publish demo course for {}", PROJECT, ex);
        }
    }
}
