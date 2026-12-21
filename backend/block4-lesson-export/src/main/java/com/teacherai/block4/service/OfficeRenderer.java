package com.teacherai.block4.service;

import com.teacherai.contract.lesson.ExportFormat;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** One ordered content model keeps print and presentation exports in sync. */
final class OfficeRenderer {
    private record Section(String title, String text, boolean code) {}

    private static List<Section> sections(LessonSnapshotDTO lesson) {
        List<Section> sections = new ArrayList<>();
        var sources = new LinkedHashSet<String>();
        sections.add(new Section(lesson.title(), "第 " + lesson.versionNo() + " 版\n\n学习目标\n"
                + String.join("\n", lesson.learningObjectives()), false));
        for (var block : lesson.blocks()) {
            StringBuilder body = new StringBuilder();
            if (block.markdownContent() != null) body.append(block.markdownContent());
            var quiz = block.exercisePayload();
            if (quiz != null) {
                body.append("\n").append(quiz.question());
                if (quiz.options() != null) quiz.options().forEach(o ->
                        body.append("\n").append(o.key()).append("  ").append(o.text()));
                body.append("\n答案：").append(quiz.correctKey());
                if (quiz.explanation() != null) body.append("\n解析：").append(quiz.explanation());
            }
            if (block.citedChunkIds() != null) sources.addAll(block.citedChunkIds());
            String title = block.title() == null ? block.blockId() : block.title();
            sections.add(new Section(title, body.toString(), false));
            var code = block.codePayload();
            if (code != null) {
                sections.add(new Section(title + " · " + code.language(), code.sourceCode(), true));
                if (code.variants() != null) code.variants().forEach(v ->
                        sections.add(new Section(v.label(), v.sourceCode(), true)));
            }
        }
        if (lesson.glossary() != null && !lesson.glossary().isEmpty()) {
            sections.add(new Section("术语表", String.join("\n", lesson.glossary().stream()
                    .map(t -> t.term() + "  " + t.formalDef()).toList()), false));
        }
        if (!sources.isEmpty()) sections.add(new Section("参考来源", String.join("\n", sources), false));
        return sections;
    }

    static byte[] render(LessonSnapshotDTO lesson, ExportFormat format) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var sections = sections(lesson);
        if (format == ExportFormat.DOCX) {
            try (var doc = new XWPFDocument()) {
                for (var section : sections) {
                    var heading = doc.createParagraph();
                    heading.getCTP().addNewPPr().addNewKeepNext();
                    var title = heading.createRun();
                    title.setText(section.title());
                    title.setBold(true);
                    title.setFontSize(section == sections.getFirst() ? 24 : 16);
                    title.setColor("15594F");
                    for (String line : section.text().split("\\R", -1)) {
                        var para = doc.createParagraph();
                        if (section.code()) {
                            para.setSpacingAfter(0);
                            para.getCTP().getPPr().addNewShd().setFill("ECF3F5");
                        }
                        var run = para.createRun();
                        run.setFontFamily(section.code() ? "Consolas" : "Microsoft YaHei");
                        run.setFontSize(11);
                        run.setText(line);
                    }
                    if (section == sections.getFirst()) {
                        doc.createParagraph().createRun().setText("目录");
                        lesson.blocks().forEach(b -> doc.createParagraph().createRun().setText(b.title()));
                        doc.createParagraph().createRun().addBreak(org.apache.poi.xwpf.usermodel.BreakType.PAGE);
                    }
                }
                doc.write(bytes);
            }
        } else {
            try (var ppt = new XMLSlideShow()) {
                ppt.setPageSize(new Dimension(960, 540));
                for (var section : sections) {
                    List<String> lines = wrap(section.text());
                    for (int i = 0; i < lines.size(); i += 13) {
                        XSLFSlide slide = ppt.createSlide();
                        String heading = section.title();
                        if (heading.codePointCount(0, heading.length()) > 29)
                            heading = heading.substring(0, heading.offsetByCodePoints(0, 28)) + "…";
                        box(slide, heading + (i == 0 ? "" : "（续）"), 24, 58, 25, false);
                        box(slide, String.join("\n", lines.subList(i, Math.min(i + 13, lines.size()))),
                                90, 415, 17, section.code());
                    }
                }
                ppt.write(bytes);
            }
        }
        return bytes.toByteArray();
    }

    private static List<String> wrap(String body) {
        List<String> lines = new ArrayList<>();
        for (String line : body.split("\\R", -1)) {
            int start = 0;
            while (line.codePointCount(start, line.length()) > 44) {
                int end = line.offsetByCodePoints(start, 44);
                lines.add(line.substring(start, end));
                start = end;
            }
            lines.add(line.substring(start));
        }
        return lines;
    }

    private static void box(XSLFSlide slide, String text, int top, int height, int size, boolean code) {
        var box = slide.createTextBox();
        box.setAnchor(new Rectangle(48, top, 864, height));
        if (code) box.setFillColor(new Color(0xECF3F5));
        box.setText(text);
        for (var paragraph : box.getTextParagraphs()) {
            paragraph.setSpaceAfter(0d);
            for (var run : paragraph.getTextRuns()) {
                run.setFontFamily(code ? "Consolas" : "Microsoft YaHei");
                run.setFontSize((double) size);
                run.setBold(top == 24);
                run.setFontColor(new Color(top == 24 ? 0x15594F : 0x213449));
            }
        }
    }
}
