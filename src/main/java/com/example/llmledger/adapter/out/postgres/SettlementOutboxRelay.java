package com.example.llmledger.adapter.out.postgres;

import com.example.llmledger.adapter.out.redis.RedisCreditReservations;
import com.example.llmledger.domain.settlement.Settlement;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
public final class SettlementOutboxRelay {
    private static final Logger LOG = LoggerFactory.getLogger(SettlementOutboxRelay.class);
    private static final int MAX_BATCHES_PER_FLUSH = 32;
    private static final int LOAD_CONCURRENCY = 16;

    private final RedisCreditReservations reservations;
    private final SettlementLedgerService ledger;

    public SettlementOutboxRelay(RedisCreditReservations reservations, SettlementLedgerService ledger) {
        this.reservations = reservations;
        this.ledger = ledger;
    }

    @Scheduled(fixedDelayString = "${gateway.settlement.relay-delay:PT1S}")
    public Mono<Void> flush() {
        return Mono.defer(() -> reservations.recoverExpired().thenMany(
            Mono.defer(this::flushBatch).repeat(MAX_BATCHES_PER_FLUSH - 1).takeUntil(keepGoing -> !keepGoing)
        ).then());
    }

    private Mono<Boolean> flushBatch() {
        return reservations.pending()
            .flatMap(id -> reservations.load(id)
                .onErrorResume(error -> defer(id, error).then(Mono.empty())), LOAD_CONCURRENCY)
            .collectList().flatMap(batch -> batch.isEmpty() ? Mono.just(false) : persist(batch));
    }

    private Mono<Boolean> persist(List<Settlement> batch) {
        if (batch.size() == 1) {
            return persistIndividually(batch.getFirst()).thenReturn(true);
        }
        var ids = batch.stream().map(settlement -> settlement.hold().requestId()).toList();
        return ledger.recordBatch(batch).thenReturn(true)
            .onErrorResume(error -> {
                LOG.warn("Settlement batch of {} could not be written; retrying entries individually", batch.size(), error);
                return Flux.fromIterable(batch).concatMap(this::persistIndividually).then(Mono.just(false));
            })
            .flatMap(written -> {
                if (!written) {
                    return Mono.just(false);
                }
                // On a Redis acknowledgment failure the whole batch remains eligible for safe replay.
                return reservations.acknowledge(ids).thenReturn(true);
            });
    }

    private Mono<Void> persistIndividually(Settlement settlement) {
        var id = settlement.hold().requestId();
        return ledger.record(settlement).thenReturn(true)
            .onErrorResume(error -> {
                LOG.warn("Settlement ledger retries exhausted for {}, moving to DLQ", id, error);
                return reservations.quarantine(id).thenReturn(false);
            })
            .flatMap(written -> written ? reservations.acknowledge(id) : Mono.empty())
            .onErrorResume(error -> defer(id, error));
    }

    private Mono<Void> defer(UUID id, Throwable error) {
        LOG.warn("Settlement outbox processing failed for {}; deferring delivery", id, error);
        return reservations.defer(id);
    }
}
