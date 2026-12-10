package com.teacherai.contract.lesson;

/**
 * 供区块 3（教学编排）调用的课时校验与首版提交接口（由区块 4 实现）。
 */
public interface LessonVersionService {

    ValidationResultDTO validateCandidate(LessonCandidateDTO candidate);

    VersionCommitResultDTO commitAndRenderHtml(String projectId, LessonCandidateDTO candidate, String commitNote);
}
