package com.system.hms.support;

import java.time.LocalDate;

/** Small conversions shared between endpoints. */
public final class Values {

    private Values() {
    }

    public static LocalDate toLocalDate(Object value) {
        if (value == null) return null;
        if (value instanceof java.sql.Date sqlDate) return sqlDate.toLocalDate();
        if (value instanceof LocalDate localDate) return localDate;
        return LocalDate.parse(value.toString());
    }

}
