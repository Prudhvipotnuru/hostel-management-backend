package com.system.hms.support;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;

/**
 * Resolves who is asking and which hostel they are asking about. Every endpoint
 * goes through here, so the tenant check lives in exactly one place.
 */
@Component
public class HostelAccess {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(HostelAccess.class);

    private final JdbcTemplate jdbc;

    public HostelAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID ownedHostel(Authentication auth, String hostelHeader) {
        UUID hostelId;
        try {
            hostelId = UUID.fromString(hostelHeader);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "X-Hostel-Id must be a UUID");
        }
        Integer count = jdbc.queryForObject("SELECT count(*) FROM hostels WHERE id = ? AND owner_id = ?",
                Integer.class, hostelId, ownerId(auth));
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Hostel not found");
        }
        return hostelId;
    }

    /** Optional features granted to this owner. Absent key = not granted. */
    public java.util.List<String> ownerFeatures(UUID ownerId) {
        java.util.List<String> stored = jdbc.queryForList(
                "SELECT feature_key FROM owner_features WHERE owner_id = ? ORDER BY feature_key",
                String.class, ownerId);
        return FeatureKeys.resolve(stored, message -> LOG.warn("{}", message));
    }

    public UUID ownerId(Authentication auth) {
        return UUID.fromString(auth.getName());
    }

    public void requireResident(UUID hostelId, UUID residentId, boolean mustBeActive) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM residents WHERE id = ? AND hostel_id = ?
                  AND (? = false OR status = 'ACTIVE')
                """, Integer.class, residentId, hostelId, mustBeActive);
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Resident not found");
        }
    }

    // ---- pagination helpers -------------------------------------------------
}
