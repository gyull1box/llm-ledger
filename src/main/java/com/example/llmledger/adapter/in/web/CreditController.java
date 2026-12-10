package com.example.llmledger.adapter.in.web;

import com.example.llmledger.adapter.out.postgres.SettlementLedger;
import com.example.llmledger.adapter.out.redis.RedisCreditReservations;
import com.example.llmledger.domain.settlement.SettlementView;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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

    public record RequestSettlement(UUID requestId, SettlementView settlement) {}

    public record Credits(UUID userId, long balanceCredits, SettlementLedger.Summary settlement) {}
}
