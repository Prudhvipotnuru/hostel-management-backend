package com.system.hms.api;

import com.system.hms.api.dto.CheckoutRequest;
import com.system.hms.rent.RentRecordService;
import com.system.hms.rent.RentSql;
import com.system.hms.support.HostelAccess;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Checking a resident out: what the settlement would be, the checkout itself,
 * and what happens to the security deposit.
 */
@RestController
@RequestMapping("/api/v1")
public class CheckoutController extends ApiSupport {

    private final JdbcTemplate jdbc;
    private final RentRecordService rentRecordService;
    private final TransactionTemplate tx;

    public CheckoutController(JdbcTemplate jdbc, HostelAccess hostelAccess,
                              RentRecordService rentRecordService,
                              org.springframework.transaction.PlatformTransactionManager transactions) {
        super(hostelAccess);
        this.jdbc = jdbc;
        this.rentRecordService = rentRecordService;
        this.tx = new TransactionTemplate(transactions);
    }

    /**
     * What the settlement would be, without writing anything: it runs the real
     * settlement inside a transaction and rolls it back, so the preview can
     * never drift from what the checkout will do. Keep it that way - do not
     * call settleAtCheckout from here without the rollback.
     */
    @GetMapping("/residents/{residentId}/checkout-preview")
    public Map<String, Object> checkoutPreview(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                               @PathVariable UUID residentId,
                                               @RequestParam(required = false) LocalDate on,
                                               @RequestParam(required = false) BigDecimal charge) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireActiveResident(hostelId, residentId);
        LocalDate checkoutOn = on == null ? today() : on;
        requireCheckoutDate(hostelId, residentId, checkoutOn);
        requireChargeNotNegative(charge);

        Map<String, Object> preview = tx.execute(status -> {
            Map<String, Object> settled = rentRecordService.settleAtCheckout(hostelId, residentId, checkoutOn,
                    null, null, null, null, charge);
            Map<String, Object> out = new java.util.LinkedHashMap<>(settled);
            BigDecimal rent = jdbc.queryForObject(
                    "SELECT COALESCE(sum(amount), 0) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                    BigDecimal.class, residentId, hostelId);
            BigDecimal paid = jdbc.queryForObject(
                    "SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                    BigDecimal.class, residentId, hostelId);
            // the preview settled with "keep", so the rent total carries the
            // retained charge - report what was billed for the stay itself
            BigDecimal retained = settled.get("retainedUnusedRent") == null
                    ? BigDecimal.ZERO : new BigDecimal(String.valueOf(settled.get("retainedUnusedRent")));
            BigDecimal billed = rent.subtract(retained);
            out.put("checkedOutOn", checkoutOn);
            out.put("rentBilled", billed);
            out.put("totalPaid", paid);
            out.put("amountDue", billed.subtract(paid).max(BigDecimal.ZERO));
            out.put("unusedRent", paid.subtract(billed).max(BigDecimal.ZERO));
            out.put("depositHeld", depositHeld(hostelId, residentId));
            // every charge still owed, oldest first, so the dialog can show what
            // makes up the rent: "18 Dec - 26 Dec 1,890" + "27 Dec 210"
            // the charges of the cycle being settled, one line each: a cycle
            // split by a rent change is two lines, and both belong to the bill
            // whether he has paid them or not
            List<Map<String, Object>> records = jdbc.queryForList("""
                    WITH ordered AS (
                        SELECT r.period_start::text AS "from", r.period_end::text AS "to",
                               r.amount, r.record_type AS "type", t.cycle_day,
                               COALESCE(sum(r.amount) OVER (
                                   """ + RentSql.oldestFirstClause("r") + """
                                   ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
                               ), 0) AS prior
                        FROM rent_records r JOIN resident_rent_terms t ON t.id = r.rent_terms_id
                        WHERE r.resident_id = ? AND r.hostel_id = ?
                          AND r.record_type IN ('CYCLE_RENT', 'PRORATION')
                    )
                    SELECT "from", "to", amount, "type", cycle_day,
                           amount - LEAST(amount, GREATEST(? - prior, 0)) AS outstanding
                    FROM ordered
                    ORDER BY "from"
                    """, residentId, hostelId, paid);
            int settledIdx = -1;
            for (int i = 0; i < records.size(); i++) {
                if (checkoutOn.toString().equals(String.valueOf(records.get(i).get("to")))) settledIdx = i;
            }
            List<Map<String, Object>> lines = new java.util.ArrayList<>();
            if (settledIdx >= 0) {
                // walk back through the split halves to the start of the cycle
                int first = settledIdx;
                while (first > 0) {
                    LocalDate startOfRecord = LocalDate.parse(String.valueOf(records.get(first).get("from")));
                    Object cd = records.get(first).get("cycle_day");
                    int cycleDay = cd == null ? 0 : ((Number) cd).intValue();
                    boolean cycleStart = cycleDay > 0
                            && startOfRecord.getDayOfMonth() == Math.min(cycleDay, startOfRecord.lengthOfMonth());
                    if (cycleStart) break;
                    first--;
                }
                for (int i = first; i <= settledIdx; i++) {
                    Map<String, Object> record = records.get(i);
                    Map<String, Object> line = new java.util.LinkedHashMap<>();
                    line.put("from", record.get("from"));
                    line.put("to", record.get("to"));
                    line.put("amount", record.get("amount"));
                    line.put("recordType", record.get("type"));
                    // what is still unpaid on this charge, oldest paid first
                    line.put("outstanding", record.get("outstanding"));
                    // the charge this checkout settles is the one the owner may edit
                    line.put("settled", i == settledIdx);
                    lines.add(line);
                }
            }
            out.put("lines", lines);

            // the bills before the one being settled, newest first: the dialog
            // shows them in an accordion so an old 1,000 does not vanish behind
            // the total
            if (!lines.isEmpty()) {
                out.put("earlierLines", jdbc.query("""
                        WITH ordered AS (
                            SELECT r.period_start::text AS "from", r.period_end::text AS "to",
                                   r.amount, r.record_type AS "type",
                                   COALESCE(sum(r.amount) OVER (
                                       """ + RentSql.oldestFirstClause("r") + """
                                       ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
                                   ), 0) AS prior
                            FROM rent_records r
                            WHERE r.resident_id = ? AND r.hostel_id = ?
                        )
                        SELECT "from", "to", amount, "type",
                               amount - LEAST(amount, GREATEST(? - prior, 0)) AS outstanding
                        FROM ordered
                        WHERE "to" <= ?
                        ORDER BY "from" DESC
                        """, (rs, rowNum) -> {
                    Map<String, Object> line = new java.util.LinkedHashMap<>();
                    line.put("from", rs.getString("from"));
                    line.put("to", rs.getString("to"));
                    line.put("amount", rs.getBigDecimal("amount"));
                    line.put("recordType", rs.getString("type"));
                    line.put("outstanding", rs.getBigDecimal("outstanding"));
                    return line;
                }, residentId, hostelId, paid, String.valueOf(lines.get(0).get("from"))));
            } else {
                out.put("earlierLines", java.util.List.of());
            }
            status.setRollbackOnly();
            return out;
        });
        return preview;
    }

    @PostMapping("/residents/{residentId}/checkouts")
    @Transactional
    public Map<String, Object> checkOut(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                         @PathVariable UUID residentId, @Valid @RequestBody CheckoutRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireActiveResident(hostelId, residentId, true);
        LocalDate checkoutOn = request.checkedOutOn();
        requireCheckoutDate(hostelId, residentId, checkoutOn);
        requireChargeNotNegative(request.chargeAmount());

        jdbc.update("UPDATE bed_allocations SET ended_on = ? WHERE resident_id = ? AND hostel_id = ? AND ended_on IS NULL",
                checkoutOn, residentId, hostelId);
        jdbc.update("UPDATE residents SET status = 'CHECKED_OUT', checked_out_on = ?, updated_at = now() WHERE id = ?",
                checkoutOn, residentId);

        boolean refundUnused = "REFUND".equalsIgnoreCase(request.unusedRent() == null ? "" : request.unusedRent().trim());
        String refundMethod = request.refundMethod() == null || request.refundMethod().isBlank()
                ? "CASH" : request.refundMethod().trim().toUpperCase();
        if (!Set.of("CASH", "UPI", "BANK_TRANSFER").contains(refundMethod)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unknown refund method. Use CASH, UPI or BANK_TRANSFER.");
        }

        // charge only the days he was actually there, and close the account:
        // unused rent is refunded or kept as a charge
        Map<String, Object> settlement = rentRecordService.settleAtCheckout(hostelId, residentId, checkoutOn,
                refundUnused, request.refundAmount(), refundMethod, ownerId(auth), request.chargeAmount());

        Map<String, Object> deposit = settleDeposit(auth, hostelId, residentId, checkoutOn, request);

        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("residentId", residentId);
        out.put("status", "CHECKED_OUT");
        out.put("checkedOutOn", checkoutOn);
        out.put("rentDuesRemainPayable", true);
        out.put("settlement", settlement);
        out.put("deposit", deposit);
        return out;
    }

    /** The deposit side of a checkout: clear dues, deduct for damages, leave the rest refundable. */
    private Map<String, Object> settleDeposit(Authentication auth, UUID hostelId, UUID residentId,
                                              LocalDate checkoutOn, CheckoutRequest request) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        BigDecimal held = BigDecimal.ZERO;
        BigDecimal applied = BigDecimal.ZERO;
        BigDecimal deducted = BigDecimal.ZERO;
        if (features(auth).contains(com.system.hms.support.FeatureKeys.SECURITY_DEPOSITS)) {
            held = depositHeld(hostelId, residentId);
            BigDecimal rent = jdbc.queryForObject(
                    "SELECT COALESCE(sum(amount), 0) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                    BigDecimal.class, residentId, hostelId);
            BigDecimal paid = jdbc.queryForObject(
                    "SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                    BigDecimal.class, residentId, hostelId);
            BigDecimal due = rent.subtract(paid).max(BigDecimal.ZERO);

            if (Boolean.TRUE.equals(request.useDepositForDues()) && due.signum() > 0 && held.signum() > 0) {
                applied = due.min(held).setScale(2, RoundingMode.HALF_UP);
                depositTransaction(hostelId, residentId, "DEDUCTION", applied, checkoutOn,
                        "Adjusted against rent dues at checkout", ownerId(auth));
                jdbc.update("""
                        INSERT INTO rent_payments
                          (hostel_id, resident_id, amount, payment_date, method, note, recorded_by_owner_id)
                        VALUES (?, ?, ?, ?, 'DEPOSIT', ?, ?)
                        """, hostelId, residentId, applied, checkoutOn,
                        "Deposit adjusted against rent dues", ownerId(auth));
                held = held.subtract(applied);
            }
            if (request.deductAmount() != null && request.deductAmount().signum() > 0 && held.signum() > 0) {
                deducted = request.deductAmount().min(held).setScale(2, RoundingMode.HALF_UP);
                String reason = request.deductReason() == null || request.deductReason().isBlank()
                        ? "Deducted at checkout" : request.deductReason().trim();
                depositTransaction(hostelId, residentId, "DEDUCTION", deducted, checkoutOn, reason, ownerId(auth));
                held = held.subtract(deducted);
            }
        }
        out.put("usedForDues", applied);
        out.put("deducted", deducted);
        out.put("refundable", held.max(BigDecimal.ZERO));
        return out;
    }

    private BigDecimal depositHeld(UUID hostelId, UUID residentId) {
        return jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                """, BigDecimal.class, residentId, hostelId);
    }

    private void depositTransaction(UUID hostelId, UUID residentId, String type, BigDecimal amount,
                                    LocalDate on, String reason, UUID ownerId) {
        jdbc.update("""
                INSERT INTO security_deposit_transactions
                  (hostel_id, resident_id, transaction_type, amount, transaction_date, reason, recorded_by_owner_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, hostelId, residentId, type, amount, on, reason, ownerId);
    }

    /**
     * The resident has to exist and still be living here. Saying "not found"
     * for someone who checked out reads like a bug, so say what happened.
     */
    private void requireActiveResident(UUID hostelId, UUID residentId) {
        requireActiveResident(hostelId, residentId, false);
    }

    /**
     * @param lock true while checking out: the row lock makes two checkouts
     *             arriving together settle once - the second sees CHECKED_OUT
     *             instead of refunding the deposit twice
     */
    private void requireActiveResident(UUID hostelId, UUID residentId, boolean lock) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status FROM residents WHERE id = ? AND hostel_id = ?" + (lock ? " FOR UPDATE" : ""),
                residentId, hostelId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Resident not found");
        }
        if (!"ACTIVE".equals(String.valueOf(rows.get(0).get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This resident has already checked out.");
        }
    }

    /** What the owner charges for the stay: nothing, or a positive amount. */
    private void requireChargeNotNegative(BigDecimal charge) {
        if (charge != null && charge.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The rent to charge can't be negative.");
        }
    }

    /** Checkout is a date that has happened: not in the future, not before he joined. */
    private void requireCheckoutDate(UUID hostelId, UUID residentId, LocalDate checkoutOn) {
        if (checkoutOn.isAfter(today())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The checkout date can't be after today.");
        }
        LocalDate joinedOn = jdbc.queryForObject(
                "SELECT joined_on FROM residents WHERE id = ? AND hostel_id = ?",
                LocalDate.class, residentId, hostelId);
        if (joinedOn != null && checkoutOn.isBefore(joinedOn)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The checkout date can't be before the day he joined (" + joinedOn + ").");
        }
    }

}
