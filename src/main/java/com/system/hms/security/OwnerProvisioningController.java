package com.system.hms.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/owners")
public class OwnerProvisioningController {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final String provisioningKey;

    public OwnerProvisioningController(JdbcTemplate jdbc, PasswordEncoder passwordEncoder,
                                       @Value("${hms.provisioning-key:}") String provisioningKey) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.provisioningKey = provisioningKey;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createOwner(@RequestHeader(name = "X-Provisioning-Key", required = false) String suppliedKey,
                                           @Valid @RequestBody CreateOwnerRequest request) {
        if (provisioningKey == null || provisioningKey.length() < 32) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Owner provisioning is disabled until HMS_PROVISIONING_KEY is configured");
        }
        if (suppliedKey == null || !MessageDigest.isEqual(
                provisioningKey.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                suppliedKey.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid provisioning key");
        }
        if ((request.email() == null || request.email().isBlank())
                && (request.phoneNumber() == null || request.phoneNumber().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide an email address or phone number");
        }
        String email = request.email() == null || request.email().isBlank()
                ? null : request.email().trim().toLowerCase();
        String phone = request.phoneNumber() == null || request.phoneNumber().isBlank()
                ? null : request.phoneNumber().replaceAll("[\\s()-]", "");
        UUID id = jdbc.queryForObject("""
                INSERT INTO owners (full_name, email, phone_number, password_hash)
                VALUES (?, ?, ?, ?)
                RETURNING id
                """, UUID.class, request.fullName().trim(), email, phone,
                passwordEncoder.encode(request.password()));
        return Map.of("id", id, "fullName", request.fullName().trim(),
                "email", email == null ? "" : email, "phoneNumber", phone == null ? "" : phone);
    }

    public record CreateOwnerRequest(
            @NotBlank String fullName,
            @Email String email,
            String phoneNumber,
            @NotBlank @Size(min = 12, max = 72) String password) {
    }
}