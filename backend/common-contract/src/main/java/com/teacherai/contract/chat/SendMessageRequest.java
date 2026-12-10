package com.teacherai.contract.chat;

import java.util.List;

public record SendMessageRequest(
        String content,
        InputType inputType,
        List<String> boundMaterialIds
) {}
