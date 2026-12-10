package com.teacherai.contract.lesson;

import java.util.List;
import java.util.Optional;

/**
 * 供区块 5（代码互动沙箱）调用的只读代码示例查询接口（由区块 4 实现）。
 */
public interface LessonCodeQueryService {

    List<CodeBlockDTO> getCodeBlocks(String versionId);

    Optional<CodeBlockDTO> getCodeBlock(String versionId, String blockId);
}
