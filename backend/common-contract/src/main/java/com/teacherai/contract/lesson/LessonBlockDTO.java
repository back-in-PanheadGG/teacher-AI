package com.teacherai.contract.lesson;

import java.util.List;

public record LessonBlockDTO(
        String blockId,
        BlockType blockType,
        String title,
        String markdownContent,
        CodePayloadDTO codePayload,
        List<String> citedChunkIds
) {}
