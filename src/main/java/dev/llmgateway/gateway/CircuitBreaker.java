package dev.llmgateway.gateway;

import java.time.Duration;
import java.util.function.LongSupplier;

public final class CircuitBreaker {
    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int threshold;
    private final long cooldownNanos;
    private final LongSupplier clock;
    private State state = State.CLOSED;
    private int failures;
    private long openedAt;
    private long generation;
    private boolean probing;

    public CircuitBreaker(int threshold, Duration cooldown, LongSupplier clock) {
        this.threshold = threshold;
        this.cooldownNanos = cooldown.toNanos();
        this.clock = clock;
    }

    public synchronized long acquire() {
        advance();
        if (state == State.OPEN || probing) {
            return -1;
        }
        probing = state == State.HALF_OPEN;
        return generation;
    }

    public synchronized void success(long permit) {
        if (permit == generation) {
            if (state == State.HALF_OPEN) {
                generation++;
            }
            state = State.CLOSED;
            probing = false;
            failures = 0;
        }
    }

    public synchronized void failure(long permit) {
        if (permit == generation && (++failures >= threshold || state == State.HALF_OPEN)) {
            state = State.OPEN;
            openedAt = clock.getAsLong();
            generation++;
            probing = false;
        }
    }

    public synchronized void abandon(long permit) {
        if (permit == generation) {
            probing = false;
            if (state == State.HALF_OPEN) {
                generation++;
            }
        }
    }

    public synchronized Snapshot snapshot() {
        advance();
        return new Snapshot(state, failures);
    }

    private void advance() {
        if (state == State.OPEN && clock.getAsLong() - openedAt >= cooldownNanos) {
            state = State.HALF_OPEN;
        }
    }

    public record Snapshot(State state, int failures) {}
}
