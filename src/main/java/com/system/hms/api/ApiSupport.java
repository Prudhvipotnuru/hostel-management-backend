package com.system.hms.api;

import com.system.hms.support.HostelAccess;
import com.system.hms.support.Paging;
import org.springframework.security.core.Authentication;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Shared plumbing for the API controllers: resolving the caller and the hostel
 * they are acting on, and the paging rules every list endpoint follows.
 */
public abstract class ApiSupport {

    /** The app's calendar: India Standard Time, whatever the server's zone is. */
    protected static final java.time.ZoneId IST = java.time.ZoneId.of("Asia/Kolkata");

    /** Today, in the app's calendar. */
    protected static java.time.LocalDate today() {
        return java.time.LocalDate.now(IST);
    }

    private final HostelAccess hostelAccess;

    protected ApiSupport(HostelAccess hostelAccess) {
        this.hostelAccess = hostelAccess;
    }

    protected UUID ownedHostel(Authentication auth, String hostelHeader) {
        return hostelAccess.ownedHostel(auth, hostelHeader);
    }

    /** Optional features granted to this owner. Absent key = not granted. */
    protected List<String> features(Authentication auth) {
        return hostelAccess.ownerFeatures(ownerId(auth));
    }

    /** Refuses the request unless the owner was sold this feature. */
    protected void requireFeature(Authentication auth, String key) {
        if (!features(auth).contains(key)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN,
                    "This feature is not included in your plan.");
        }
    }

    protected UUID ownerId(Authentication auth) {
        return hostelAccess.ownerId(auth);
    }

    protected void requireResident(UUID hostelId, UUID residentId, boolean mustBeActive) {
        hostelAccess.requireResident(hostelId, residentId, mustBeActive);
    }

    protected static int clampSize(int size) {
        return Paging.clampSize(size);
    }

    protected static int pageOffset(int page, int size) {
        return Paging.pageOffset(page, size);
    }

    protected static Map<String, Object> pageOf(List<Map<String, Object>> content, long total, int page, int size) {
        return Paging.pageOf(content, total, page, size);
    }
}
