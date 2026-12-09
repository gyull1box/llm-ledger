package com.example.llmledger.adapter.out.postgres;

import com.example.llmledger.adapter.out.redis.RedisCreditReservations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
public final class SettlementOutboxRelay {
    private static final Logger LOG = LoggerFactory.getLogger(SettlementOutboxRelay.class);

    private final RedisCreditReservations reservations;
    private final SettlementLedgerService ledger;

    public SettlementOutboxRelay(RedisCreditReservations reservations, SettlementLedgerService ledger) {
        this.reservations = reservations;
        this.ledger = ledger;
    }

    @Scheduled(fixedDelayString = "${gateway.settlement.relay-delay:PT1S}")
    public Mono<Void> flush() {
        return Mono.defer(() -> reservations.recoverExpired().thenMany(reservations.pending())
            .concatMap(id -> reservations.load(id)
                .flatMap(settlement -> ledger.record(settlement)
                    .thenReturn(true)
                    .onErrorResume(error -> {
                        LOG.warn("Settlement ledger retries exhausted for {}, moving to DLQ", id, error);
                        return reservations.quarantine(id).thenReturn(false);
                    }))
                .flatMap(written -> written ? reservations.acknowledge(id) : Mono.empty())
                .onErrorResume(error -> {
                    LOG.warn("Settlement outbox processing failed for {}; deferring delivery", id, error);
                    return reservations.defer(id);
                }))
            .then());
    }
}
