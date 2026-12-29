package com.system.hms.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final String COOKIE_NAME = "hms_refresh";
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(AuthController.class);

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LoginAttempts loginAttempts;
    private final int refreshDays;
    private final boolean secureCookie;
    private final SecureRandom secureRandom = new SecureRandom();

    public AuthController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder, JwtService jwtService,
                          LoginAttempts loginAttempts,
                          @Value("${hms.refresh-days:30}") int refreshDays,
                          @Value("${hms.refresh-cookie-secure:false}") boolean secureCookie) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.loginAttempts = loginAttempts;
        this.refreshDays = refreshDays;
        this.secureCookie = secureCookie;
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest,
                                     HttpServletResponse response) {
        String attemptKey = attemptKey(request.identifier(), httpRequest);
        if (loginAttempts.blocked(attemptKey)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many attempts. Please try again in a few minutes.");
        }
    	//user details with given mail or phoneNumber are being fetched from the database
        var owners = jdbc.queryForList("""
                SELECT id, full_name, email, phone_number, password_hash
                FROM owners
                WHERE (email IS NOT NULL AND lower(email) = lower(?))
                   OR (phone_number IS NOT NULL AND phone_number = ?)
                """, request.identifier().trim(), request.identifier().replaceAll("[\\s()-]", ""));
        //password supplied by the user is being verified with the actual password
        if (owners.size() != 1 || !passwordEncoder.matches(request.password(), (String) owners.getFirst().get("password_hash"))) {
            loginAttempts.recordFailure(attemptKey);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid login or password");
        }
        loginAttempts.clear(attemptKey);
        var owner = owners.getFirst();
        UUID ownerId = (UUID) owner.get("id");
        String refresh = newRefreshToken();
        storeRefreshToken(ownerId, refresh);
        addRefreshCookie(response, refresh, Duration.ofDays(refreshDays), secureFor(httpRequest));
        return loginResponse(owner);
    }

    @PostMapping("/refresh")
    public Map<String, Object> refresh(@CookieValue(name = COOKIE_NAME, required = false) String existing,
                                       HttpServletRequest httpRequest, HttpServletResponse response) {
        if (existing == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh session is missing");
        }
        String hash = sha256(existing);
        var tokens = jdbc.queryForList("""
                SELECT t.id AS refresh_token_id, t.owner_id AS id, o.full_name, o.email, o.phone_number
                FROM owner_refresh_tokens t JOIN owners o ON o.id = t.owner_id
                WHERE t.token_hash = ? AND t.revoked_at IS NULL AND t.expires_at > now()
                """, hash);
        if (tokens.size() != 1) {
            clearRefreshCookie(response, secureFor(httpRequest));
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh session is expired or invalid");
        }
        var token = tokens.getFirst();
        jdbc.update("UPDATE owner_refresh_tokens SET revoked_at = now() WHERE id = ? AND revoked_at IS NULL", token.get("refresh_token_id"));
        String replacement = newRefreshToken();
        storeRefreshToken((UUID) token.get("id"), replacement);
        addRefreshCookie(response, replacement, Duration.ofDays(refreshDays), secureFor(httpRequest));
        return loginResponse(token);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@CookieValue(name = COOKIE_NAME, required = false) String refresh,
                       HttpServletRequest httpRequest, HttpServletResponse response) {
        if (refresh != null) {
            jdbc.update("UPDATE owner_refresh_tokens SET revoked_at = now() WHERE token_hash = ? AND revoked_at IS NULL",
                    sha256(refresh));
        }
        clearRefreshCookie(response, secureFor(httpRequest));
    }

    private List<String> ownerFeatures(UUID ownerId) {
        List<String> stored = jdbc.queryForList(
                "SELECT feature_key FROM owner_features WHERE owner_id = ? ORDER BY feature_key",
                String.class, ownerId);
        return com.system.hms.support.FeatureKeys.resolve(stored, message -> LOG.warn("{}", message));
    }

    @GetMapping("/me")
    public Map<String, Object> me(org.springframework.security.core.Authentication authentication) {
        UUID ownerId = UUID.fromString(authentication.getName());
        var owners = jdbc.queryForList("""
                SELECT id, full_name AS "fullName", email, phone_number AS "phoneNumber"
                FROM owners WHERE id = ?
                """, ownerId);
        if (owners.size() != 1) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Owner account no longer exists");
        }
        Map<String, Object> owner = owners.getFirst();
        owner.put("features", ownerFeatures(ownerId));
        return owner;
    }

    private Map<String, Object> loginResponse(Map<String, Object> owner) {
        return Map.of("accessToken", jwtService.issueAccessToken((UUID) owner.get("id")),
                "tokenType", "Bearer", "expiresIn", 60 * 15,
                "owner", Map.of("id", owner.get("id"), "fullName", owner.get("full_name"),
                        "email", owner.get("email") == null ? "" : owner.get("email"),
                        "phoneNumber", owner.get("phone_number") == null ? "" : owner.get("phone_number"),
                        "features", ownerFeatures((UUID) owner.get("id"))));
    }

    private void storeRefreshToken(UUID ownerId, String token) {
        jdbc.update("""
                INSERT INTO owner_refresh_tokens (owner_id, token_hash, expires_at)
                VALUES (?, ?, now() + (? * interval '1 day'))
                """, ownerId, sha256(token), refreshDays);
    }

    private String newRefreshToken() {
        byte[] random = new byte[48];
        secureRandom.nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not hash refresh token", exception);
        }
    }

    /**
     * The key the brake counts under: the identifier written the way the lookup
     * reads it - an email lower-cased, a phone number without its formatting -
     * plus the caller's address.
     *
     * <p>Without the normalisation "98765 43210" and "9876543210" are two
     * buckets for one account, which is ten more guesses each. Without the
     * address, anyone could lock an owner out by guessing wrong.
     */
    private static String attemptKey(String identifier, HttpServletRequest request) {
        String trimmed = identifier.trim();
        String who = trimmed.contains("@")
                ? trimmed.toLowerCase()
                : trimmed.replaceAll("[\\s()-]", "");
        return who + "|" + request.getRemoteAddr();
    }

    /**
     * A cookie is Secure when the request that set it came over HTTPS, whatever
     * the environment says - so a deployment behind a TLS proxy cannot forget
     * the flag. HMS_REFRESH_COOKIE_SECURE can still force it on.
     */
    private boolean secureFor(HttpServletRequest request) {
        return secureCookie || request.isSecure();
    }

    private void addRefreshCookie(HttpServletResponse response, String token, Duration maxAge, boolean secure) {
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, token).httpOnly(true)
                .secure(secure).sameSite("Strict").path("/api/v1/auth").maxAge(maxAge).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void clearRefreshCookie(HttpServletResponse response, boolean secure) {
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, "").httpOnly(true)
                .secure(secure).sameSite("Strict").path("/api/v1/auth").maxAge(Duration.ZERO).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public record LoginRequest(@NotBlank String identifier, @NotBlank String password) {
    }
}
