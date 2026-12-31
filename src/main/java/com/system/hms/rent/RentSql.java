package com.system.hms.rent;

/** The rules every balance figure in the app shares. */
public final class RentSql {

    private RentSql() {
    }

    /**
     * The order payments are allocated in: the oldest bill is paid first, and
     * two bills due on the same day are settled in the order they were raised.
     *
     * <p>Five queries depend on this being the same everywhere - the dues list,
     * the resident's ledger, the aging buckets, the checkout preview and the
     * "who pays next" date. Change it here, not in one of them.
     *
     * @param alias the table alias the query gives rent_records
     */
    public static String oldestFirstClause(String alias) {
        return "ORDER BY " + alias + ".due_date, " + alias + ".period_start, "
                + alias + ".created_at, " + alias + ".id\n";
    }
}
