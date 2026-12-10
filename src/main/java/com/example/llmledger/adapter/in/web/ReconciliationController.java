package com.example.llmledger.adapter.in.web;

import com.example.llmledger.adapter.out.redis.BalanceReconciliation;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

@RestController
final class ReconciliationController {
    private final BalanceReconciliation reconciliation;
    private final byte[] adminDigest;

    ReconciliationController(BalanceReconciliation reconciliation,
                             @Value("${gateway.reconciliation.admin-token-sha256:}") String adminHash) {
        if (!adminHash.isEmpty() && !adminHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid reconciliation administrator token hash");
        }
        this.reconciliation = reconciliation;
        this.adminDigest = HexFormat.of().parseHex(adminHash);
    }

    @PostMapping("/v1/admin/reconcile/{userId}")
    Mono<BalanceReconciliation.Result> reconcile(@PathVariable UUID userId, @RequestHeader HttpHeaders headers) {
        List<String> values = headers.get(HttpHeaders.AUTHORIZATION);
        if (values == null || values.size() != 1) {
            return Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        }
        String authorization = values.getFirst();
        if (!authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        }
        String token = authorization.substring(7);
        if (adminDigest.length == 0 || !token.matches("[A-Za-z0-9_-]{43}")
                || !MessageDigest.isEqual(adminDigest, digest(token))) {
            return Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN));
        }
        return reconciliation.reconcile(userId)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }

    private static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}
