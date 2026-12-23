package com.teacherai.contract.lesson;

import java.util.List;
import java.util.Optional;

/**
 * 供 Block 6/7/8 在完成发布态校验或教师鉴权后，只读查询不可变课时快照及版本摘要。
 * 调用方负责上述校验，本接口不隐式执行教师所有权（owner）拦截。
 */
public interface LessonSnapshotQueryService {

    Optional<LessonSnapshotDTO> findVersionSnapshot(String versionId);

    Optional<LessonSnapshotDTO> findLatestVersionSnapshot(String projectId);

    List<LessonVersionSummaryDTO> listProjectVersionsReadOnly(String projectId);
}
