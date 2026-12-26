package com.teacherai.block4.service;

import com.teacherai.contract.lesson.ExportFormat;
import com.teacherai.contract.lesson.LessonSnapshotDTO;

import java.io.IOException;

public final class OfficeExportTestBridge {
    private OfficeExportTestBridge() {
    }

    public static byte[] render(LessonSnapshotDTO snapshot, ExportFormat format) throws IOException {
        return OfficeRenderer.render(snapshot, format);
    }
}
