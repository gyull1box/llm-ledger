package com.example.llmledger.adapter.out.redis;

import static com.example.llmledger.adapter.out.redis.SettlementQueueAlerts.Condition.DEAD_LETTERS;
import static com.example.llmledger.adapter.out.redis.SettlementQueueAlerts.Condition.OUTBOX_DELAY;
import static com.example.llmledger.adapter.out.redis.SettlementQueueAlerts.Condition.STALE_SAMPLE;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SettlementQueueAlertsTest {
    private final SettlementQueueAlerts alerts = new SettlementQueueAlerts(
        Duration.ofSeconds(30), 2, Duration.ofSeconds(15));

    @Test
    void opensQueueConditionsAtTheirThresholdAndClearsOnFreshRecovery() {
        assertEquals(Set.of(), alerts.evaluate(Set.of(), true, 29_999, 1, 0));
        var active = alerts.evaluate(Set.of(), true, 30_000, 2, 0);
        assertEquals(Set.of(OUTBOX_DELAY, DEAD_LETTERS), active);
        assertEquals(active, alerts.evaluate(active, true, 32_000, 3, 0));
        assertEquals(Set.of(), alerts.evaluate(active, true, 0, 0, 0));
    }

    @Test
    void preservesQueueAlertsAcrossFailedSamplesAndMarksStaleAtThreshold() {
        var previous = Set.of(DEAD_LETTERS);
        assertEquals(previous, alerts.evaluate(previous, false, 0, 0, Duration.ofSeconds(14).toNanos()));
        var stale = alerts.evaluate(previous, false, 0, 0, Duration.ofSeconds(15).toNanos());
        assertEquals(Set.of(DEAD_LETTERS, STALE_SAMPLE), stale);
        assertEquals(Set.of(DEAD_LETTERS), alerts.evaluate(stale, true, 0, 2, 0));
    }
}
