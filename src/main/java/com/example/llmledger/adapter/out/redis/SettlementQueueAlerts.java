package com.example.llmledger.adapter.out.redis;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;

record SettlementQueueAlerts(Duration outboxDelay, long deadLetterCount, Duration staleAfter) {
    SettlementQueueAlerts {
        if (outboxDelay.isZero() || outboxDelay.isNegative() || deadLetterCount < 1
                || staleAfter.isZero() || staleAfter.isNegative()) {
            throw new IllegalArgumentException("Settlement alert thresholds must be positive");
        }
    }

    Set<Condition> evaluate(Set<Condition> previous, boolean sampled, long readyDelayMillis,
                            long deadLetters, long elapsedNanos) {
        var active = EnumSet.noneOf(Condition.class);
        if (sampled) {
            if (Duration.ofMillis(readyDelayMillis).compareTo(outboxDelay) >= 0) {
                active.add(Condition.OUTBOX_DELAY);
            }
            if (deadLetters >= deadLetterCount) {
                active.add(Condition.DEAD_LETTERS);
            }
        } else {
            // A failed read cannot prove that a previously observed backlog has recovered.
            active.addAll(previous);
            if (Duration.ofNanos(elapsedNanos).compareTo(staleAfter) >= 0) {
                active.add(Condition.STALE_SAMPLE);
            }
        }
        return Set.copyOf(active);
    }

    enum Condition {
        OUTBOX_DELAY, DEAD_LETTERS, STALE_SAMPLE
    }
}
