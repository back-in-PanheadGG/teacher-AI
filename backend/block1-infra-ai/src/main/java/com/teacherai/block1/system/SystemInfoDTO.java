package com.teacherai.block1.system;

import com.teacherai.contract.tts.TtsCapabilityDTO;

/**
 * 系统运行状态响应 DTO（字段与前端工作台及 {@code frontend/demo.mjs} 探活约定严格兼容）。
 */
public record SystemInfoDTO(
        String currentTeacherId,
        int activeSseConnections,
        String chatModel,
        MockFlagsDTO mockFlags,
        TtsCapabilityDTO tts
) {
    public SystemInfoDTO(String currentTeacherId, int activeSseConnections, String chatModel, MockFlagsDTO mockFlags) {
        this(currentTeacherId, activeSseConnections, chatModel, mockFlags, null);
    }

    /**
     * 各业务区块当前 Mock 开关快照。
     */
    public record MockFlagsDTO(
            boolean appAiMock,
            boolean block2Rag,
            boolean block3Chat,
            boolean block4Lesson,
            boolean block4Code,
            boolean block5Runtime
    ) {
    }
}
