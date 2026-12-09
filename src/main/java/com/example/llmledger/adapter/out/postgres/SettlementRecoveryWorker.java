package com.example.llmledger.adapter.out.postgres;

import com.example.llmledger.adapter.out.redis.SettlementDeadLetters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
public final class SettlementRecoveryWorker {
    private static final Logger LOG = LoggerFactory.getLogger(SettlementRecoveryWorker.class);

    private final SettlementDeadLetters deadLetters;
    private final SettlementLedgerService ledger;

    public SettlementRecoveryWorker(SettlementDeadLetters deadLetters, SettlementLedgerService ledger) {
        this.deadLetters = deadLetters;
        this.ledger = ledger;
    }

    @Scheduled(fixedDelayString = "${gateway.settlement.recovery-delay:PT10S}")
    public Mono<Void> recover() {
        return deadLetters.readBatch().collectList().flatMapMany(Flux::fromIterable)
            .flatMap(record -> Mono.defer(() -> {
                var settlement = deadLetters.decode(record);
                return ledger.record(settlement)
                    .then(deadLetters.acknowledge(record, settlement.hold().requestId()));
            }).onErrorResume(error -> {
                LOG.warn("Dead-letter settlement {} remains pending", record.getId(), error);
                return Mono.empty();
            }), 4)
            .then();
    }
}

