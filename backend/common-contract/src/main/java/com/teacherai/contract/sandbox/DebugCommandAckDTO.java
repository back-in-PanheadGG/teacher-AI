package com.teacherai.contract.sandbox;

public record DebugCommandAckDTO(
        boolean accepted,
        String sessionStatus
) {}
