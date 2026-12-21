package com.teacherai.block3.support;

import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonVersionService;
import com.teacherai.contract.lesson.ValidationResultDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** 区块 4 校验/提交桩：可编排前 N 次校验失败，验证自愈重试与失败回滚。 */
public class FakeLessonVersionService implements LessonVersionService {

    private final AtomicInteger validateCalls = new AtomicInteger();
    private final AtomicInteger commitCalls = new AtomicInteger();
    private final AtomicInteger failuresLeft = new AtomicInteger();
    private final List<LessonCandidateDTO> committedCandidates = new CopyOnWriteArrayList<>();

    public void reset() {
        validateCalls.set(0);
        commitCalls.set(0);
        failuresLeft.set(0);
        committedCandidates.clear();
    }

    public void failNextValidations(int count) {
        failuresLeft.set(Math.max(0, count));
    }

    public int validateCalls() {
        return validateCalls.get();
    }

    public int commitCalls() {
        return commitCalls.get();
    }

    public List<LessonCandidateDTO> committedCandidates() {
        return List.copyOf(committedCandidates);
    }

    @Override
    public ValidationResultDTO validateCandidate(LessonCandidateDTO candidate) {
        validateCalls.incrementAndGet();
        if (failuresLeft.getAndUpdate(current -> current > 0 ? current - 1 : 0) > 0) {
            return ValidationResultDTO.fail(List.of("TEST_GATE: 候选课时缺少关键教学块或引用不合规"));
        }
        return ValidationResultDTO.ok();
    }

    @Override
    public VersionCommitResultDTO commitAndRenderHtml(String projectId, LessonCandidateDTO candidate, String commitNote) {
        int no = commitCalls.incrementAndGet();
        committedCandidates.add(candidate);
        String versionId = "ver-test-" + no;
        return new VersionCommitResultDTO(
                versionId, "lesson-" + projectId, no, null,
                "/api/versions/" + versionId + "/preview", commitNote, Instant.now()
        );
    }
}
