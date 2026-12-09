package com.example.llmledger.domain.settlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class OptimizationDecisionTest {

    @Test
    void existingHoldsHaveSkippedMetadata() {
        var hold = new Settlement.Hold(UUID.randomUUID(), UUID.randomUUID(), "hash", 50);

        assertEquals("SKIPPED", hold.optimization().status());
        assertEquals(0, hold.optimization().originalEstimatedTokens());
        assertEquals(0, hold.optimization().savedTokens());
    }

    @Test
    void recordsSavingsOnlyForAcceptedQuotes() {
        var accepted = new OptimizationDecision.Accepted(100, 20);
        var rejected = new OptimizationDecision.Rejected(100);

        assertEquals("ACCEPTED", accepted.status());
        assertEquals(20, accepted.savedTokens());
        assertEquals("REJECTED", rejected.status());
        assertEquals(100, rejected.originalEstimatedTokens());
        assertEquals(0, rejected.savedTokens());
    }

    @Test
    void rejectsInvalidTokenEstimates() {
        assertThrows(IllegalArgumentException.class, () -> new OptimizationDecision.Accepted(100, 101));
        assertThrows(IllegalArgumentException.class, () -> new OptimizationDecision.Accepted(100, -1));
        assertThrows(IllegalArgumentException.class, () -> new OptimizationDecision.Rejected(-1));
    }
}
