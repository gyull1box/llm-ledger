package com.example.llmledger.adapter.out.postgres;

import com.example.llmledger.domain.settlement.Settlement;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

@Component
public final class SettlementLedgerService {
    private final SettlementLedger ledger;

    public SettlementLedgerService(SettlementLedger ledger) {
        this.ledger = ledger;
    }

    public Mono<Void> recordBatch(List<Settlement> settlements) {
        return Mono.defer(() -> ledger.recordBatch(settlements));
    }

    public Mono<Void> record(Settlement settlement) {
        return Mono.defer(() -> ledger.record(settlement))
            .retryWhen(Retry.backoff(3, Duration.ofMillis(200))
                .onRetryExhaustedThrow((spec, signal) -> signal.failure()));
    }
}

