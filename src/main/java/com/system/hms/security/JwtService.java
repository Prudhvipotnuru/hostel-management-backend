package com.system.hms.security;

import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@Component
public class JwtService {
    private static final String HEADER = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private final ObjectMapper objectMapper;
    private final String secret;
    private final long accessTokenMinutes;

    public JwtService(ObjectMapper objectMapper,
                      @Value("${hms.jwt.secret:}") String secret,
                      @Value("${hms.jwt.access-minutes:15}") long accessTokenMinutes) {
        this.objectMapper = objectMapper;
        this.secret = secret;
        this.accessTokenMinutes = accessTokenMinutes;
    }

    public String issueAccessToken(UUID ownerId) {
        requireSecret();
        long issuedAt = Instant.now().getEpochSecond();
        Map<String, Object> claims = Map.of("sub", ownerId.toString(), "iat", issuedAt,
                "exp", issuedAt + accessTokenMinutes * 60, "iss", "hms");
        try {
            String payload = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(objectMapper.writeValueAsBytes(claims));
            String content = HEADER + "." + payload;
            return content + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(content));
        } catch (Exception exception) {
            throw new IllegalStateException("Could not create access token", exception);
        }
    }

    public UUID verifyAccessToken(String token) {
        requireSecret();
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length != 3) throw new IllegalArgumentException("Invalid access token");
            String content = parts[0] + "." + parts[1];
            byte[] suppliedSignature = Base64.getUrlDecoder().decode(parts[2]);
            if (!java.security.MessageDigest.isEqual(sign(content), suppliedSignature)) {
                throw new IllegalArgumentException("Invalid access token signature");
            }
            Map<String, Object> claims = objectMapper.readValue(
                    Base64.getUrlDecoder().decode(parts[1]), Map.class);
            long expiresAt = ((Number) claims.get("exp")).longValue();
            if (expiresAt <= Instant.now().getEpochSecond() || !"hms".equals(claims.get("iss"))) {
                throw new IllegalArgumentException("Expired or invalid access token");
            }
            return UUID.fromString((String) claims.get("sub"));
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException("Invalid access token", exception);
        }
    }

    private byte[] sign(String content) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(content.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("Could not sign access token", exception);
        }
    }

    private void requireSecret() {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("HMS_JWT_SECRET must be set to a value of at least 32 characters");
        }
    }
}