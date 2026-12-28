package com.system.hms.api.dto;

import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Request body for CheckoutRequest.
 *
 * @param unusedRent    KEEP (default) or REFUND - what happens to rent paid for days he will not stay
 * @param refundAmount  how much of that unused rent to give back (null = all of it)
 * @param refundMethod  CASH, UPI or BANK_TRANSFER
 * @param useDepositForDues  use the security deposit to clear what he still owes
 * @param deductAmount  what to keep from the deposit for damages or cleaning
 * @param chargeAmount  the rent to charge for the stay, or null for days x rate
 */
public record CheckoutRequest(@NotNull LocalDate checkedOutOn,
                              String unusedRent,
                              BigDecimal refundAmount,
                              String refundMethod,
                              Boolean useDepositForDues,
                              BigDecimal deductAmount,
                              String deductReason,
                              // what to charge for the stay, when the owner wants
                              // something other than the days he stayed
                              BigDecimal chargeAmount) {
}
