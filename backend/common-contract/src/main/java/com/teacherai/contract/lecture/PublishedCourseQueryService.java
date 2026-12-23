package com.teacherai.contract.lecture;

import java.util.List;
import java.util.Optional;

public interface PublishedCourseQueryService {

    Optional<CoursePublicationDTO> findPublication(String publicationId);

    Optional<CoursePublicationDTO> findPublishedCourse(String publicationId);

    List<CoursePublicationDTO> listPublishedCourses();

    Optional<LectureScriptDTO> findScript(String scriptId);

    boolean isVersionPublished(String versionId);

    boolean isCodeSandboxAllowedForPublishedVersion(String versionId);
}
