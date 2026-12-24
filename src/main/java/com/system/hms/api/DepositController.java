package com.system.hms.api;

import java.util.Set;

import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.system.hms.support.HostelAccess;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.system.hms.api.dto.*;

/** Security deposit transactions. */
@RestController
@RequestMapping("/api/v1")
public class DepositController extends ApiSupport {
    private final JdbcTemplate jdbc;

    public DepositController(JdbcTemplate jdbc, HostelAccess hostelAccess) {
        super(hostelAccess);
        this.jdbc = jdbc;
    }

    @GetMapping("/residents/{residentId}/deposit-transactions")
    public Map<String, Object> deposits(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                         @PathVariable UUID residentId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireFeature(auth, com.system.hms.support.FeatureKeys.SECURITY_DEPOSITS);
        requireResident(hostelId, residentId, false);
        List<Map<String, Object>> transactions = jdbc.queryForList("""
                SELECT id, transaction_type AS "transactionType", amount,
                       transaction_date AS "transactionDate", reason
                FROM security_deposit_transactions
                WHERE resident_id = ? AND hostel_id = ?
                ORDER BY transaction_date DESC, created_at DESC
                """, residentId, hostelId);
        BigDecimal balance = jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                """, BigDecimal.class, residentId, hostelId);
        return Map.of("residentId", residentId, "balance", balance, "transactions", transactions);
    }

    @PostMapping("/residents/{residentId}/deposit-transactions")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> addDepositTransaction(Authentication auth,
            @RequestHeader("X-Hostel-Id") String hostelHeader, @PathVariable UUID residentId,
            @Valid @RequestBody DepositRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireFeature(auth, com.system.hms.support.FeatureKeys.SECURITY_DEPOSITS);
        requireResident(hostelId, residentId, false);
        String type = request.transactionType().trim().toUpperCase();
        if (!Set.of("COLLECTION", "DEDUCTION", "REFUND").contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported deposit transaction type");
        }
        if (!type.equals("COLLECTION")) {
            if (request.reason() == null || request.reason().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A reason is required for deposit deductions and refunds");
            }
            jdbc.queryForObject("SELECT id FROM residents WHERE id = ? AND hostel_id = ? FOR UPDATE",
                    UUID.class, residentId, hostelId);
            BigDecimal balance = jdbc.queryForObject("""
                    SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                    FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                    """, BigDecimal.class, residentId, hostelId);
            if (request.amount().compareTo(balance) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Deposit transaction exceeds the available balance");
            }
        }
        UUID id = jdbc.queryForObject("""
                INSERT INTO security_deposit_transactions
                  (hostel_id, resident_id, transaction_type, amount, transaction_date, reason, recorded_by_owner_id)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, residentId, type, request.amount(), request.transactionDate(),
                request.reason(), ownerId(auth));
        return Map.of("id", id, "residentId", residentId, "transactionType", type,
                "amount", request.amount(), "transactionDate", request.transactionDate());
    }
}
