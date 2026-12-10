package com.teacherai.block2.parser;

import com.teacherai.contract.model.FrameSummaryDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.TranscriptResultDTO;
import com.teacherai.contract.model.TranscriptSegmentDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 音视频解析器：调用区块 1 的 {@link ModelAdapterClient#transcribeAudio} 与
 * {@link ModelAdapterClient#analyzeKeyframes} 完成多模态适配，证据锚点为 <b>时间段</b>
 * （如 {@code 00:01:20-00:02:05}）。
 *
 * <p>关键设计：本模块<b>绝不直接发起外部大模型 HTTP 请求</b>（红线：统一走区块 1 的适配中台）。
 * 因此这里只依赖契约接口，开发期区块 1 的 Mock 会返回确定性的转写文本与关键帧描述，
 * 让音视频链路在完全离线、零 API 费用的条件下也能跑通。</p>
 */
@Component
public class MediaMaterialParser implements MaterialParser {

    private static final Logger log = LoggerFactory.getLogger(MediaMaterialParser.class);

    /** 纯音频：只能做 ASR 转写，绝对不能调用视觉关键帧理解。 */
    private static final Set<String> AUDIO_EXTENSIONS = Set.of(
            "mp3", "wav", "m4a", "aac", "flac", "ogg", "amr"
    );

    /** 视频：先 ASR 转写，再做关键帧多模态理解。 */
    private static final Set<String> VIDEO_EXTENSIONS = Set.of(
            "mp4", "mov", "avi", "mkv", "webm", "flv"
    );

    private static final Set<String> EXTENSIONS = java.util.stream.Stream
            .concat(AUDIO_EXTENSIONS.stream(), VIDEO_EXTENSIONS.stream())
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private final ModelAdapterClient modelAdapterClient;

    public MediaMaterialParser(ModelAdapterClient modelAdapterClient) {
        this.modelAdapterClient = modelAdapterClient;
    }

    @Override
    public Set<String> supportedExtensions() {
        return EXTENSIONS;
    }

    private static boolean isVideo(String extension) {
        return extension != null && VIDEO_EXTENSIONS.contains(extension.toLowerCase(java.util.Locale.ROOT));
    }

    @Override
    public ParsedDocument parse(Path file, String extension) {
        List<ParsedSegment> segments = new ArrayList<>();
        String path = file.toAbsolutePath().toString();

        try {
            TranscriptResultDTO transcript = modelAdapterClient.transcribeAudio(path);
            if (transcript != null && transcript.segments() != null) {
                for (TranscriptSegmentDTO segment : transcript.segments()) {
                    if (segment == null || segment.text() == null || segment.text().isBlank()) {
                        continue;
                    }
                    String locator = TextNormalizer.formatTimestamp(segment.startSec())
                            + "-" + TextNormalizer.formatTimestamp(segment.endSec());
                    segments.add(new ParsedSegment(TextNormalizer.normalize(segment.text()), locator, null));
                }
            }
        } catch (Exception ex) {
            log.warn("音视频转写失败: {}", ex.getMessage());
            throw new MaterialParseException("音视频转写失败: " + ex.getMessage(), ex);
        }

        // 只有视频才有画面：音频格式一律不做关键帧理解。
        // 否则 Mock 会给音频混进假的“视频板书”切片，真实模型则要把整份音频送去视觉模型后才报错。
        if (isVideo(extension)) {
            appendKeyframeSegments(path, segments);
        } else {
            log.debug("音频资料 {} 跳过关键帧理解（仅做 ASR 转写）", extension);
        }

        if (segments.isEmpty()) {
            throw new MaterialParseException("音视频未获得任何转写或关键帧内容");
        }
        String title = file.getFileName().toString();
        return new ParsedDocument(title, extension, segments);
    }

    /**
     * 关键帧多模态理解（仅视频调用）。
     *
     * <p>失败只降级不整体失败：视觉适配层不可用时，只要有 ASR 转写结果就仍然算解析成功。</p>
     */
    private void appendKeyframeSegments(String path, List<ParsedSegment> segments) {
        try {
            List<FrameSummaryDTO> frames = modelAdapterClient.analyzeKeyframes(path);
            if (frames == null) {
                return;
            }
            for (FrameSummaryDTO frame : frames) {
                if (frame == null) {
                    continue;
                }
                String text = TextNormalizer.normalize(
                        (frame.summary() == null ? "" : frame.summary())
                                + (frame.ocrText() == null || frame.ocrText().isBlank()
                                ? "" : "\n画面文字：" + frame.ocrText()));
                if (text.isEmpty()) {
                    continue;
                }
                String label = frame.timestampLabel() == null ? "关键帧" : frame.timestampLabel();
                segments.add(new ParsedSegment(text, "关键帧 " + label, "视频关键帧"));
            }
        } catch (Exception ex) {
            log.debug("关键帧理解已跳过（适配层不支持或该视频无可提取画面）: {}", ex.getMessage());
        }
    }
}
