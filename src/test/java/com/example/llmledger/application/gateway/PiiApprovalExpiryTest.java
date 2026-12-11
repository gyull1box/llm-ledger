package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PiiApprovalExpiryTest {
    @Test
    void rejectsExpiredApprovalAndSignsTheExpiration() {
        var user = UUID.randomUUID();
        var request = UUID.randomUUID();
        var input = ChatInput.text("고객명: 홍길동");
        var issuedAt = Instant.parse("2026-12-11T01:00:00Z");
        var original = PiiGuardService.review(user, request, "chat", input, null, issuedAt);
        assertEquals(issuedAt.plusSeconds(300), original.expiresAt());
        assertNull(PiiGuardService.review(user, request, "chat", input, original.approvalId(),
            original.expiresAt().minusSeconds(1)));

        var fresh = PiiGuardService.review(user, request, "chat", input, original.approvalId(), original.expiresAt());
        assertNotEquals(original.approvalId(), fresh.approvalId());
        assertEquals(original.expiresAt().plusSeconds(300), fresh.expiresAt());
        assertNull(PiiGuardService.review(user, request, "chat", input, fresh.approvalId(), original.expiresAt()));

        String extended = (original.expiresAt().getEpochSecond() + 1)
            + original.approvalId().substring(original.approvalId().indexOf('.'));
        assertNotNull(PiiGuardService.review(user, request, "chat", input, extended, issuedAt.plusSeconds(1)));
    }
}
