package com.example.llmledger.application.port;

import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import java.util.UUID;
import reactor.core.publisher.Mono;

public interface CreditReservations {
    enum Decision { ACCEPTED, INSUFFICIENT, DUPLICATE, CONFLICT, UNKNOWN_ACCOUNT, QUOTE_EXPIRED, QUOTE_IN_USE }

    Mono<Decision> reserve(Hold hold);

    Mono<Void> settle(Settlement settlement);

    default Mono<Void> checkpoint(Settlement partial) {
        return Mono.empty();
    }

    default Mono<Boolean> recordedOrHeld(UUID requestId) {
        return Mono.just(false);
    }
}
