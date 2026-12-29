package com.system.hms.security;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A brake on password guessing: after a handful of wrong passwords, the same
 * identifier from the same address waits a few minutes before it is asked
 * again.
 *
 * <p>Keyed by the identifier AND the address. Keyed by the identifier alone, an
 * attacker who knows an owner's email could lock the owner out of his own
 * account at will - ten wrong passwords, fifteen minutes, repeat.
 *
 * <p>Kept in memory: one instance, no schema, and a restart forgives everyone.
 * It does not reach a second instance, so a scaled-out deployment would need a
 * shared store (Redis, or a small table) behind these same two methods.
 */
@Component
public class LoginAttempts {

    static final int MAX_ATTEMPTS = 10;
    static final Duration WINDOW = Duration.ofMinutes(15);
    /** the map is capped so a spray of made-up identifiers cannot grow it for ever */
    static final int MAX_KEYS = 10_000;

    private record Window(int count, Instant startedAt) {
        boolean expired() {
            return Duration.between(startedAt, Instant.now()).compareTo(WINDOW) > 0;
        }
    }

    private final Map<String, Window> attempts = new ConcurrentHashMap<>();

    /** True when this key has failed too often to be asked again yet. */
    public boolean blocked(String key) {
        Window window = attempts.get(key);
        if (window == null) return false;
        if (window.expired()) {
            attempts.remove(key);
            return false;
        }
        return window.count() >= MAX_ATTEMPTS;
    }

    public void recordFailure(String key) {
        if (attempts.size() >= MAX_KEYS && !attempts.containsKey(key)) {
            attempts.entrySet().removeIf(entry -> entry.getValue().expired());
            if (attempts.size() >= MAX_KEYS) {
                // still full of live entries: forget the one waiting longest
                attempts.entrySet().stream()
                        .min(Comparator.comparing(entry -> entry.getValue().startedAt()))
                        .ifPresent(oldest -> attempts.remove(oldest.getKey(), oldest.getValue()));
            }
        }
        attempts.merge(key, new Window(1, Instant.now()),
                (old, fresh) -> old.expired()
                        ? fresh
                        : new Window(old.count() + 1, old.startedAt()));
    }

    public void clear(String key) {
        attempts.remove(key);
    }
}
