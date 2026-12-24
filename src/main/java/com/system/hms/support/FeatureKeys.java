package com.system.hms.support;

import java.util.List;
import java.util.Set;

/**
 * The optional features a hostel can be granted.
 *
 * <p>A row in {@code hostel_features} is the grant. Because rows are written by
 * hand, a typo would silently mean "feature off" - so an unknown key is logged
 * rather than ignored.
 */
public final class FeatureKeys {

    /** Automatic rent reminders. Costs money per message and contacts residents. */
    public static final String AUTO_REMINDERS = "AUTO_REMINDERS";

    public static final Set<String> KNOWN = Set.of(AUTO_REMINDERS);

    private FeatureKeys() {
    }

    /** Keeps the keys the app understands, reporting any it does not. */
    public static List<String> resolve(List<String> stored, java.util.function.Consumer<String> warn) {
        return stored.stream()
                .filter(key -> {
                    if (!KNOWN.contains(key)) {
                        warn.accept("Unknown feature key in hostel_features: " + key);
                        return false;
                    }
                    return true;
                })
                .toList();
    }
}
