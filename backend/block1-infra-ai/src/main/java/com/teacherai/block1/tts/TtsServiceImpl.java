package com.teacherai.block1.tts;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.tts.TtsCapabilityDTO;
import com.teacherai.contract.tts.TtsProvider;
import com.teacherai.contract.tts.TtsRequest;
import com.teacherai.contract.tts.TtsSynthesisResult;
import com.teacherai.contract.tts.TtsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class TtsServiceImpl implements TtsService {
    private static final Logger log = LoggerFactory.getLogger(TtsServiceImpl.class);
    private static final Pattern CACHE_FILE = Pattern.compile("[0-9a-f]{64}\\.(mp3|wav)");
    private static final String FALLBACK =
            "服务端 TTS 未配置（可通过 TTS_API_KEY 或 AZURE_TTS_KEY 启用），当前已降级使用浏览器原生语音合成";

    private final TtsProperties properties;
    private final InfraProperties infra;
    private final List<TtsProvider> providers;

    public TtsServiceImpl(TtsProperties properties, InfraProperties infra, List<TtsProvider> providers) {
        this.properties = properties;
        this.infra = infra;
        this.providers = providers;
    }

    private Optional<TtsProvider> selected() {
        String mode = properties.getProvider().strip().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "auto", "azure", "openai-compatible" -> providers.stream()
                    .filter(p -> mode.equals("auto") || mode.equals(p.providerId()))
                    .filter(TtsProvider::isConfigured).findFirst();
            default -> Optional.empty();
        };
    }

    @Override
    public TtsCapabilityDTO getCapability() {
        return selected().map(TtsProvider::capability).orElseGet(() ->
                new TtsCapabilityDTO(false, "browser-fallback", properties.getVoice(), List.of(), true, FALLBACK));
    }

    @Override
    public List<String> preloadSegments(List<TtsRequest> requests) {
        if (selected().isEmpty() || requests == null) {
            return List.of();
        }
        return requests.stream().limit(5).map(this::synthesize).map(TtsSynthesisResult::cacheKey).toList();
    }

    @Override
    public TtsSynthesisResult synthesize(TtsRequest request) {
        if (request == null || request.text() == null || request.text().isBlank()
                || request.text().codePointCount(0, request.text().length()) > 2000) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "合成文本不能为空且不能超过 2000 字");
        }
        TtsProvider provider = selected().orElseThrow(() -> new BusinessException(ErrorCode.TTS_UNAVAILABLE, FALLBACK));
        String id = provider.providerId();
        String voice = request.normalizedVoice(properties.getVoice());
        String format = id.equals("azure") ? "mp3" : TtsAudio.format(request, properties);
        var normalized = new TtsRequest(request.text().strip(), voice, request.normalizedSpeed(), format);
        String key = cacheKey(id, normalized);
        Path file = Path.of(infra.getStorageRoot()).resolve(properties.getCacheSubdir()).resolve(key + "." + format);
        if (properties.getMaxCacheFiles() > 0 && Files.isRegularFile(file)) {
            try {
                byte[] bytes = Files.readAllBytes(file);
                if (TtsAudio.valid(bytes, format)) {
                    return TtsAudio.result(bytes, id, normalized, voice, format, key, true);
                }
            } catch (IOException ex) {
                log.warn("Unable to read TTS cache {}", key, ex);
            }
        }
        byte[] bytes = provider.synthesize(normalized).audioBytes();
        var result = TtsAudio.result(bytes, id, normalized, voice, format, key, false);
        if (properties.getMaxCacheFiles() > 0) {
            try {
                store(file, bytes);
            } catch (IOException ex) {
                log.warn("Unable to update TTS cache {}", key, ex);
            }
        }
        return result;
    }

    private static String cacheKey(String provider, TtsRequest request) {
        // Length-prefix each field so delimiters in user input cannot collide.
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String field : List.of(provider, request.voice(), Double.toString(request.normalizedSpeed()),
                    request.format(), request.text())) {
                digest.update((field.length() + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(field.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private synchronized void store(Path file, byte[] bytes) throws IOException {
        Path dir = Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(dir, "tts-", ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        try (var files = Files.list(dir)) {
            var oldestFirst = files.filter(path -> !path.equals(file))
                    .filter(path -> CACHE_FILE.matcher(path.getFileName().toString()).matches())
                    .filter(Files::isRegularFile)
                    .sorted(Comparator.comparingLong(path -> path.toFile().lastModified())).toList();
            for (int i = 0; i <= oldestFirst.size() - properties.getMaxCacheFiles(); i++) {
                Files.deleteIfExists(oldestFirst.get(i));
            }
        }
    }
}
