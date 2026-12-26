package com.system.hms;

import com.system.hms.rent.Proration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** monthly / 30 per day, with an owner's rate overriding it for one bill. */
class ProrationTest {

    @Test
    @DisplayName("the daily figure is monthly divided by 30")
    void derivedRate() {
        assertThat(Proration.derivedRate(new BigDecimal("6000"))).isEqualByComparingTo("200.00");
        assertThat(Proration.derivedRate(new BigDecimal("5500"))).isEqualByComparingTo("183.33");
        assertThat(Proration.derivedRate(new BigDecimal("5000"))).isEqualByComparingTo("166.67");
    }

    @Test
    @DisplayName("the amount is the rate times the days, rounded to paise")
    void amount() {
        assertThat(Proration.amount(new BigDecimal("6000"), null, 7)).isEqualByComparingTo("1400.00");
        assertThat(Proration.amount(new BigDecimal("5500"), null, 7)).isEqualByComparingTo("1283.31");
        assertThat(Proration.amount(new BigDecimal("6000"), null, 1)).isEqualByComparingTo("200.00");
    }

    @Test
    @DisplayName("an owner's rate wins for that bill")
    void override() {
        assertThat(Proration.amount(new BigDecimal("6000"), new BigDecimal("250"), 7))
                .isEqualByComparingTo("1750.00");
        assertThat(Proration.amount(new BigDecimal("6000"), new BigDecimal("150"), 7))
                .isEqualByComparingTo("1050.00");
    }
}
