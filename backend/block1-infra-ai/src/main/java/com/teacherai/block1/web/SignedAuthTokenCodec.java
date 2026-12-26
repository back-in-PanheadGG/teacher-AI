package com.teacherai.block1.web;

import com.teacherai.contract.common.UserRole;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * 生产可信身份签名编解码器（零外部依赖 HMAC-SHA256）：
 * <ul>
 *     <li>支持泛雅标准签名头校验（{@code userId|role|courseId|timestamp}）；</li>
 *     <li>支持服务端签发/校验的无状态签名 Bearer 令牌（{@code v1.<base64url(sub|role|exp|courseId)>.<hex-hmac>}）。</li>
 * </ul>
 */
public final class SignedAuthTokenCodec {

    public static final String TOKEN_PREFIX = "v1.";
    private static final String HMAC_ALG = "HmacSHA256";

    private SignedAuthTokenCodec() {
    }

    public record VerifiedIdentity(String userId, UserRole role, String courseId, String source) {
    }

    public static String signToken(String secret, String userId, UserRole role, long expiresAtEpochSec, String courseId) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("signing secret must not be blank");
        }
        if (userId == null || userId.isBlank() || userId.contains("|")) {
            throw new IllegalArgumentException("invalid userId");
        }
        if (role == null) {
            throw new IllegalArgumentException("role must not be null");
        }
        String safeCourseId = courseId == null ? "" : courseId.trim();
        if (safeCourseId.contains("|")) {
            throw new IllegalArgumentException("invalid courseId");
        }
        String rawPayload = String.join("|", userId.trim(), role.name(), Long.toString(expiresAtEpochSec), safeCourseId);
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(rawPayload.getBytes(StandardCharsets.UTF_8));
        String sigHex = HexFormat.of().formatHex(hmac(secret, TOKEN_PREFIX + encoded));
        return TOKEN_PREFIX + encoded + "." + sigHex;
    }

    public static Optional<VerifiedIdentity> verifyToken(String secret, String token, long nowEpochSec) {
        if (secret == null || secret.isBlank() || token == null || !token.startsWith(TOKEN_PREFIX)) {
            return Optional.empty();
        }
        String rest = token.substring(TOKEN_PREFIX.length());
        int dot = rest.indexOf('.');
        if (dot <= 0 || dot != rest.lastIndexOf('.')) {
            return Optional.empty();
        }
        String encodedPayload = rest.substring(0, dot);
        String sigHex = rest.substring(dot + 1);
        if (sigHex.length() != 64) {
            return Optional.empty();
        }
        try {
            byte[] providedSig = HexFormat.of().parseHex(sigHex);
            byte[] expectedSig = hmac(secret, TOKEN_PREFIX + encodedPayload);
            if (!MessageDigest.isEqual(expectedSig, providedSig)) {
                return Optional.empty();
            }
            String decoded = new String(Base64.getUrlDecoder().decode(encodedPayload), StandardCharsets.UTF_8);
            String[] parts = decoded.split("\\|", -1);
            if (parts.length < 3 || parts.length > 4) {
                return Optional.empty();
            }
            String userId = parts[0].trim();
            String roleText = parts[1].trim();
            long exp = Long.parseLong(parts[2].trim());
            String courseId = parts.length == 4 && !parts[3].isBlank() ? parts[3].trim() : null;
            if (userId.isBlank() || exp < nowEpochSec) {
                return Optional.empty();
            }
            Optional<UserRole> parsedRole = parseStrictRole(roleText);
            if (parsedRole.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new VerifiedIdentity(userId, parsedRole.get(), courseId, "signed-token"));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static String signFanya(String secret, String userId, String role, String courseId, long timestampEpochSec) {
        String payload = String.join("|",
                userId,
                role,
                courseId == null ? "" : courseId,
                Long.toString(timestampEpochSec));
        return HexFormat.of().formatHex(hmac(secret, payload));
    }

    public static Optional<VerifiedIdentity> verifyFanya(String secret,
                                                         String userId,
                                                         String roleText,
                                                         String courseId,
                                                         String timestampText,
                                                         String signatureHex,
                                                         long nowEpochSec,
                                                         long maxSkewSeconds) {
        if (secret == null || secret.isBlank()
                || userId == null || userId.isBlank()
                || roleText == null || roleText.isBlank()
                || timestampText == null || timestampText.isBlank()
                || signatureHex == null || signatureHex.length() != 64
                || userId.contains("|") || roleText.contains("|")
                || (courseId != null && courseId.contains("|"))) {
            return Optional.empty();
        }
        Optional<UserRole> parsedRole = parseStrictRole(roleText);
        if (parsedRole.isEmpty()) {
            return Optional.empty();
        }
        try {
            long seconds = Long.parseLong(timestampText.trim());
            if (seconds < 0 || Math.abs(nowEpochSec - seconds) > Math.max(0L, maxSkewSeconds)) {
                return Optional.empty();
            }
            String payload = String.join("|", userId, roleText, courseId == null ? "" : courseId, timestampText.trim());
            byte[] expected = hmac(secret, payload);
            byte[] provided = HexFormat.of().parseHex(signatureHex);
            if (!MessageDigest.isEqual(expected, provided)) {
                return Optional.empty();
            }
            return Optional.of(new VerifiedIdentity(userId, parsedRole.get(), courseId, "fanya-signature"));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static Optional<UserRole> parseStrictRole(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase();
        if ("TEACHER".equals(normalized) || "INSTRUCTOR".equals(normalized)) {
            return Optional.of(UserRole.TEACHER);
        }
        if ("STUDENT".equals(normalized) || "LEARNER".equals(normalized)) {
            return Optional.of(UserRole.STUDENT);
        }
        return Optional.empty();
    }

    public static boolean constantTimeEquals(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmac(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALG));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }
}
