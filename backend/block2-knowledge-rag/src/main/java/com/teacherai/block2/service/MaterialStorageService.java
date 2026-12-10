package com.teacherai.block2.service;

import com.teacherai.block2.parser.MaterialParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * 原件本地持久化服务：落盘到 {@code storage/materials/{projectId}/{materialId}.{ext}}，
 * 并<b>边写盘边算 SHA-256</b>（一次读完，避免为了算摘要再把 50MB 文件读第二遍）。
 *
 * <p>安全要点：projectId / materialId 直接参与路径拼接，必须做白名单校验，
 * 否则恶意 {@code ../../etc/passwd} 会造成路径穿越（写入存储根目录之外）。</p>
 */
@Service
public class MaterialStorageService {

    private static final Logger log = LoggerFactory.getLogger(MaterialStorageService.class);

    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    /** 存储根目录（默认 ../storage，相对 backend 工作目录，与 application.yml 保持一致）。 */
    private final Path storageRoot;

    public MaterialStorageService(@Value("${app.infra.storage-root:../storage}") String storageRoot) {
        this.storageRoot = Paths.get(storageRoot).toAbsolutePath().normalize();
        log.info("Block2 资料存储根目录: {}", this.storageRoot);
    }

    /**
     * 落盘结果。
     *
     * @param relativePath 相对存储根目录的路径（入库为 kb_material.file_path）
     * @param sha256       文件内容摘要（入库为 kb_material.sha256）
     * @param sizeBytes    文件字节数
     */
    public record StoredFile(Path absolutePath, String relativePath, String sha256, long sizeBytes) {
    }

    public Path storageRoot() {
        return storageRoot;
    }

    /**
     * 保存上传文件并同时计算 SHA-256。
     */
    public StoredFile store(String projectId, String materialId, String extension, MultipartFile file) {
        requireSafeId(projectId, "projectId");
        requireSafeId(materialId, "materialId");
        requireSafeId(extension, "extension");

        Path projectDir = storageRoot.resolve("materials").resolve(projectId);
        Path target = projectDir.resolve(materialId + "." + extension);
        try {
            Files.createDirectories(projectDir);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream raw = file.getInputStream();
                 DigestInputStream in = new DigestInputStream(raw, digest)) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            String sha256 = HexFormat.of().formatHex(digest.digest());
            long size = Files.size(target);
            String relativePath = "materials/" + projectId + "/" + materialId + "." + extension;
            return new StoredFile(target, relativePath, sha256, size);
        } catch (NoSuchAlgorithmException ex) {
            throw new MaterialParseException("JDK 不支持 SHA-256", ex);
        } catch (IOException ex) {
            deleteQuietly(target.toAbsolutePath().toString());
            throw new MaterialParseException("原件落盘失败: " + ex.getMessage(), ex);
        }
    }

    /** 把 kb_material.file_path 还原成绝对路径，并再次校验没有越出存储根目录。 */
    public Path resolve(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new MaterialParseException("原件路径为空");
        }
        Path path = storageRoot.resolve(relativePath).normalize();
        if (!path.startsWith(storageRoot)) {
            throw new MaterialParseException("非法的原件路径: " + relativePath);
        }
        return path;
    }

    public boolean exists(String relativePath) {
        try {
            return Files.exists(resolve(relativePath));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * 删除原件。文件不存在视为成功（幂等），保证 DELETE 接口可重复调用。
     *
     * @return true 表示文件已被删除或本就不存在
     */
    public boolean delete(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return true;
        }
        try {
            Path path = resolve(relativePath);
            boolean deleted = Files.deleteIfExists(path);
            if (deleted) {
                log.info("已删除原件: {}", path);
            }
            // 顺手清理空的 project 目录，避免 storage 下堆积空目录
            Path parent = path.getParent();
            if (parent != null && Files.isDirectory(parent)) {
                try (var stream = Files.list(parent)) {
                    if (stream.findAny().isEmpty()) {
                        Files.deleteIfExists(parent);
                    }
                }
            }
            return true;
        } catch (IOException ex) {
            log.warn("删除原件失败 {}: {}", relativePath, ex.getMessage());
            return false;
        }
    }

    private void deleteQuietly(String absolutePath) {
        try {
            Files.deleteIfExists(Paths.get(absolutePath));
        } catch (IOException ignored) {
            // 清理失败不影响主流程
        }
    }

    private void requireSafeId(String value, String field) {
        if (value == null || !SAFE_ID.matcher(value).matches()) {
            throw new MaterialParseException("非法的 " + field + ": " + value);
        }
    }
}
