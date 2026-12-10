package com.example.llmledger.adapter.in.web;

import com.example.llmledger.adapter.out.postgres.SettlementLedger;
import com.example.llmledger.adapter.out.redis.RedisCreditReservations;
import com.example.llmledger.domain.settlement.SettlementView;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

@RestController
public final class CreditController {
    private final RedisCreditReservations reservations;
    private final SettlementLedger ledger;

    public CreditController(RedisCreditReservations reservations, SettlementLedger ledger) {
        this.reservations = reservations;
        this.ledger = ledger;
    }

    @GetMapping("/v1/credits/{userId}")
    public Mono<Credits> credits(@PathVariable UUID userId) {
        return reservations.balance(userId)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown user")))
            .zipWith(ledger.summary(userId), (balance, summary) -> new Credits(userId, balance, summary));
    }

    @GetMapping("/v1/credits/{userId}/settlements/{requestId}")
    public Mono<RequestSettlement> settlement(@PathVariable UUID userId, @PathVariable UUID requestId) {
        var persisted = Mono.defer(() -> ledger.find(userId, requestId).cast(SettlementView.class));
        return reservations.findInFlight(userId, requestId)
            .flatMap(view -> switch (view) {
                case SettlementView.Held held -> Mono.just(held);
                case SettlementView.PendingLedger pending -> persisted.defaultIfEmpty(pending);
                case SettlementView.Recorded recorded -> Mono.just(recorded);
            })
            .switchIfEmpty(persisted)
            .map(view -> new RequestSettlement(requestId, view))
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown settlement")));
    }

    @GetMapping("/v1/credits/{userId}/settlements")
    public Mono<SettlementHistory> history(@PathVariable UUID userId,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime before,
            @RequestParam(required = false) UUID beforeRequestId) {
        if (limit < 1 || limit > 100 || (before == null) != (beforeRequestId == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use limit 1–100 and supply both cursor fields");
        }
        var cursor = before == null ? null : new SettlementLedger.Cursor(before, beforeRequestId);
        return ledger.history(userId, cursor, limit + 1).collectList().map(entries -> {
            if (entries.size() <= limit) {
                return new SettlementHistory(entries, null);
            }
            var last = entries.get(limit - 1);
            return new SettlementHistory(entries.subList(0, limit),
                new SettlementLedger.Cursor(last.settledAt(), last.requestId()));
        });
    }

    @GetMapping("/v1/credits/{userId}/usage")
    public Mono<UsageSummary> usage(@PathVariable UUID userId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to) {
        var duration = Duration.between(from, to);
        if (duration.isNegative() || duration.isZero() || duration.compareTo(Duration.ofDays(31)) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a positive period of at most 31 days");
        }
        return ledger.usage(userId, from, to).collectList().map(groups -> new UsageSummary(from, to, groups));
    }

    public record UsageSummary(OffsetDateTime from, OffsetDateTime to, List<SettlementLedger.Usage> groups) {
        public UsageSummary {
            groups = List.copyOf(groups);
        }
    }

    public record SettlementHistory(List<SettlementLedger.Entry> entries, SettlementLedger.Cursor nextCursor) {
        public SettlementHistory {
            entries = List.copyOf(entries);
        }
    }

    public record RequestSettlement(UUID requestId, SettlementView settlement) {}

    public record Credits(UUID userId, long balanceCredits, SettlementLedger.Summary settlement) {}
}
