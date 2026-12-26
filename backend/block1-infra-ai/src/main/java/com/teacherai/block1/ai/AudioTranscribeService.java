package com.teacherai.block1.ai;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.TranscriptResultDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Set;

/**
 * 教师语音片段上传暂存与 ASR 转写服务：负责格式/大小校验、临时文件清理并委托 {@link ModelAdapterClient} 完成转写。
 */
@Service
public class AudioTranscribeService {

    private static final Logger log = LoggerFactory.getLogger(AudioTranscribeService.class);
    private static final Set<String> ALLOWED_EXTS = Set.of("mp3", "wav", "webm", "m4a", "ogg", "flac");
    private static final long MAX_AUDIO_BYTES = 25L * 1024 * 1024; // 25MB

    private final ModelAdapterClient modelAdapterClient;
    private final InfraProperties infraProperties;
    private final AiProperties aiProperties;

    public AudioTranscribeService(ModelAdapterClient modelAdapterClient,
                                  InfraProperties infraProperties,
                                  AiProperties aiProperties) {
        this.modelAdapterClient = modelAdapterClient;
        this.infraProperties = infraProperties;
        this.aiProperties = aiProperties;
    }

    public AsrCapabilityDTO getCapability() {
        AsrConfigResolver.ResolvedAsrConfig resolved = AsrConfigResolver.resolve(aiProperties);
        return new AsrCapabilityDTO(
                resolved.configured(),
                resolved.available(),
                resolved.provider(),
                resolved.model(),
                resolved.statusMessage(),
                resolved.state()
        );
    }

    public record AsrCapabilityDTO(
            boolean configured,
            boolean available,
            String provider,
            String model,
            String statusMessage,
            String state
    ) {
        public AsrCapabilityDTO(boolean configured,
                                boolean available,
                                String provider,
                                String model,
                                String statusMessage) {
            this(configured, available, provider, model, statusMessage,
                    configured && available ? "configured" : ("disabled".equals(provider) ? "disabled" : "unconfigured"));
        }
    }

    public TranscriptResultDTO transcribeUploadedAudio(MultipartFile audioFile) {
        if (audioFile == null || audioFile.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "上传音频文件不能为空");
        }
        if (audioFile.getSize() > MAX_AUDIO_BYTES) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_FILE, "音频文件大小不能超过 25MB");
        }
        String originalName = audioFile.getOriginalFilename() == null ? "audio.webm" : audioFile.getOriginalFilename();
        String ext = extractExt(originalName);
        if (!ALLOWED_EXTS.contains(ext)) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_FILE,
                    "不支持的音频格式: ." + ext + "（支持 mp3/wav/webm/m4a/ogg/flac）");
        }

        Path tempDir = Path.of(infraProperties.getStorageRoot(), "tmp", "audio").toAbsolutePath().normalize();
        Path tempFile = null;
        try {
            Files.createDirectories(tempDir);
            tempFile = tempDir.resolve(IdGenerator.prefixed("asr-", 16) + "." + ext);
            try (var in = audioFile.getInputStream()) {
                Files.copy(in, tempFile, StandardCopyOption.REPLACE_EXISTING);
            }
            return modelAdapterClient.transcribeAudio(tempFile.toString());
        } catch (BusinessException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.TRANSCRIBE_FAILED, "音频暂存失败: " + ex.getMessage(), ex);
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ex) {
                    log.debug("Failed to delete temp audio file {}: {}", tempFile, ex.getMessage());
                }
            }
        }
    }

    private String extractExt(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "webm";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
