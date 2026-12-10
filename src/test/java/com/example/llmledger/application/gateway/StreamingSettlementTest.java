package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.example.llmledger.application.gateway.StreamingSettlement.Chunk;
import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import com.example.llmledger.domain.settlement.Settlement.Outcome;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

class StreamingSettlementTest {
    private final Hold hold = new Hold(UUID.randomUUID(), UUID.randomUUID(), "hash", 8);
    private final Pricing pricing = new Pricing(Pricing.Source.PRIMARY, "test", "test-model", 1);

    @Test
    void recordsOnlyEmittedTokensOnCancellation() {
        var reservations = new Reservations(Mono.just(CreditReservations.Decision.ACCEPTED));
        var gateway = new StreamingSettlement(reservations);

        StepVerifier.create(gateway.stream(hold, pricing,
                () -> Flux.just(new Chunk("first", 2)).concatWith(Flux.never())))
            .expectNext("first")
            .thenCancel()
            .verify(Duration.ofSeconds(2));

        assertEquals(1, reservations.entries.size());
        var entry = reservations.entries.getFirst();
        assertInstanceOf(Outcome.Cancelled.class, entry.outcome());
        assertEquals(2, entry.chargedCredits());
    }

    @Test
    void releasesHoldWhenClientCancelsBeforeRedisReplies() {
        var reply = Sinks.<CreditReservations.Decision>one();
        var reservations = new Reservations(reply.asMono());
        var gateway = new StreamingSettlement(reservations);

        StepVerifier.create(gateway.stream(hold, pricing, () -> Flux.never()))
            .thenCancel()
            .verify(Duration.ofSeconds(2));
        reply.emitValue(CreditReservations.Decision.ACCEPTED, Sinks.EmitFailureHandler.FAIL_FAST);

        assertEquals(1, reservations.reserveCount.get());
        assertEquals(1, reservations.entries.size());
        assertInstanceOf(Outcome.Cancelled.class, reservations.entries.getFirst().outcome());
        assertEquals(0, reservations.entries.getFirst().chargedCredits());
    }

    @Test
    void awaitsSettlementOnCompletionAndFailure() {
        var reservations = new Reservations(Mono.just(CreditReservations.Decision.ACCEPTED));
        var gateway = new StreamingSettlement(reservations);

        StepVerifier.create(gateway.stream(hold, pricing, () -> Flux.just(new Chunk("abc", 2))))
            .expectNext("abc")
            .verifyComplete();
        StepVerifier.create(gateway.stream(hold, pricing,
                () -> Flux.just(new Chunk("abc", 2)).concatWith(Flux.error(new IllegalStateException("upstream")))))
            .expectNext("abc")
            .verifyErrorMessage("upstream");

        assertEquals(List.of(new Outcome.Completed(), new Outcome.Failed()),
            reservations.entries.stream().map(Settlement::outcome).toList());
        assertEquals(List.of(2L, 2L), reservations.entries.stream().map(Settlement::chargedCredits).toList());
    }

    @Test
    void exposesSnapshotsForReceiptIssuanceAndDefersOrdinarySettlement() {
        var reservations = new Reservations(Mono.just(CreditReservations.Decision.ACCEPTED));
        var gateway = new StreamingSettlement(reservations);
        var delivery = new ClientDelivery(Mono::empty);

        var stream = gateway.streamPriced(hold, pricing, 3, () -> Flux.just(
                new StreamingSettlement.PricedChunk(new Chunk("first", 2), pricing),
                new StreamingSettlement.PricedChunk(new Chunk("second", 1), pricing)))
            .concatMap(text -> Mono.just(delivery.snapshot(false).chargedCredits()), 0)
            .contextWrite(context -> context.put(ClientDelivery.class, delivery));

        StepVerifier.create(stream).expectNext(2L, 3L).verifyComplete();
        assertEquals(6L, delivery.snapshot(true).chargedCredits());
        assertEquals(List.of(), reservations.entries);
    }

    @Test
    void closesAckWindowWhenCancellationRacesReservation() {
        var reply = Sinks.<CreditReservations.Decision>one();
        var reservations = new Reservations(reply.asMono());
        var gateway = new StreamingSettlement(reservations);
        var closes = new AtomicInteger();
        var delivery = new ClientDelivery(() -> Mono.fromRunnable(closes::incrementAndGet));

        StepVerifier.create(gateway.stream(hold, pricing, Flux::never)
                .contextWrite(context -> context.put(ClientDelivery.class, delivery)))
            .thenCancel().verify(Duration.ofSeconds(2));
        reply.emitValue(CreditReservations.Decision.ACCEPTED, Sinks.EmitFailureHandler.FAIL_FAST);

        assertEquals(1, closes.get());
        assertEquals(List.of(), reservations.entries);
    }

    private static final class Reservations implements CreditReservations {
        private final Mono<Decision> reply;
        private final AtomicInteger reserveCount = new AtomicInteger();
        private final List<Settlement> entries = new CopyOnWriteArrayList<>();

        private Reservations(Mono<Decision> reply) {
            this.reply = reply;
        }

        @Override
        public Mono<Decision> reserve(Hold hold) {
            reserveCount.incrementAndGet();
            return reply;
        }

        @Override
        public Mono<Void> settle(Settlement settlement) {
            return Mono.fromRunnable(() -> entries.add(settlement));
        }
    }
}
