package com.teacherai.contract.lesson;

import java.util.List;

public record LessonBlockDTO(
        String blockId,
        BlockType blockType,
        String title,
        String markdownContent,
        CodePayloadDTO codePayload,
        List<String> citedChunkIds,
        String sectionLabel,
        String calloutType,
        ExercisePayloadDTO exercisePayload,
        List<TermGlossDTO> terms
) {
    public LessonBlockDTO(String blockId, BlockType blockType, String title,
                          String markdownContent, CodePayloadDTO codePayload, List<String> citedChunkIds) {
        this(blockId, blockType, title, markdownContent, codePayload, citedChunkIds, null, null, null, null);
    }
}
