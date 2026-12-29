package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.StorageException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

@Service
public class DownloadTokenService {

    private static final int TOKEN_TTL_SECONDS = 300;

    private final byte[] secret;

    public record TokenClaims(UUID fileId, UUID requesterId) {
    }

    public DownloadTokenService(
            @Value("${app.download.token-secret}") String secret
    ) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Returns a base64url-encoded signed token valid for {@value TOKEN_TTL_SECONDS} seconds.
     */
    public String generateToken(UUID fileId, UUID requesterId) {
        long expiresAt = Instant.now().getEpochSecond() + TOKEN_TTL_SECONDS;
        String payload = fileId + ":" + requesterId + ":" + expiresAt;
        String sig = sign(payload);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((payload + ":" + sig).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Validates the token and returns the file and requester it was issued for.
     */
    public TokenClaims validateToken(String token) {
        String decoded;

        try {
            decoded = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw new InvalidStorageRequestException("Malformed download token");
        }

        // payload = fileId:requesterId:expiresAt   sig = last segment
        int lastColon = decoded.lastIndexOf(':');
        if (lastColon < 0) throw new InvalidStorageRequestException("Malformed download token");

        String payload = decoded.substring(0, lastColon);
        String providedSig = decoded.substring(lastColon + 1);
        String expectedSig = sign(payload);

        if (!MessageDigest.isEqual(expectedSig.getBytes(StandardCharsets.UTF_8),
                providedSig.getBytes(StandardCharsets.UTF_8))) {
            throw new InvalidStorageRequestException("Invalid download token");
        }

        String[] parts = payload.split(":", 3);
        if (parts.length != 3) throw new InvalidStorageRequestException("Malformed download token");

        long expiresAt = Long.parseLong(parts[2]);
        if (Instant.now().getEpochSecond() > expiresAt) throw new InvalidStorageRequestException("Download token expired");

        return new TokenClaims(UUID.fromString(parts[0]), UUID.fromString(parts[1]));
    }

    private String sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new StorageException("Token signing failed", ex);
        }
    }
}
