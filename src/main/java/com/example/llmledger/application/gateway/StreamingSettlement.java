package com.example.llmledger.application.gateway;

import com.example.llmledger.application.port.CreditReservations;
import com.example.llmledger.application.port.CreditReservations.Decision;
import com.example.llmledger.domain.settlement.Settlement;
import com.example.llmledger.domain.settlement.Settlement.Hold;
import com.example.llmledger.domain.settlement.Settlement.Outcome;
import com.example.llmledger.domain.settlement.Settlement.Pricing;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public final class StreamingSettlement {
    private final CreditReservations reservations;

    public StreamingSettlement(CreditReservations reservations) {
        this.reservations = reservations;
    }

    public Flux<String> stream(Hold hold, Pricing pricing, Supplier<Flux<Chunk>> upstream) {
        return streamPriced(hold, pricing, () -> upstream.get().map(chunk -> new PricedChunk(chunk, pricing)));
    }

    public Flux<String> streamPriced(Hold hold, Pricing pricing, Supplier<Flux<PricedChunk>> upstream) {
        return streamPriced(hold, pricing, 0, upstream);
    }

    public Flux<String> streamPriced(Hold hold, Pricing pricing, int promptTokens, Supplier<Flux<PricedChunk>> upstream) {
        return execute(hold, () -> {
            var usage = new AtomicReference<>(new Meter(0, pricing, false));
            return new Execution(Flux.defer(upstream).concatMap(priced -> {
                var meter = usage.updateAndGet(previous -> previous.admit(priced, hold));
                if (meter.closed()) {
                    return Mono.empty();
                }
                return handoff(priced.chunk().text(), new Settlement(hold, new Outcome.Failed(), meter.tokens(),
                    meter.tokens() * meter.pricing().creditsPerToken(), meter.pricing()));
            }, 0), outcome -> {
                var meter = usage.getAndUpdate(old -> new Meter(old.tokens(), old.pricing(), true));
                long input = outcome instanceof Outcome.Completed && meter.tokens() > 0 ? promptTokens : 0;
                return new Settlement(hold, outcome, meter.tokens(),
                    (input + meter.tokens()) * meter.pricing().creditsPerToken(), meter.pricing());
            });
        });
    }

    Flux<String> handoff(String text, Settlement partial) {
        return Flux.deferContextual(context -> {
            var delivery = context.<ClientDelivery>getOrEmpty(ClientDelivery.class);
            if (delivery.isPresent()) {
                delivery.get().output(partial);
                return Flux.just(text);
            }
            // Checkpoint after downstream onNext and before handing off another chunk.
            return Flux.just(text).concatWith(Mono.defer(() -> reservations.checkpoint(partial)).then(Mono.empty()));
        });
    }

    Flux<String> execute(Hold hold, Supplier<Execution> factory) {
        return Flux.deferContextual(context -> Flux.usingWhen(
            Mono.fromSupplier(() -> new Session(Mono.defer(() -> reservations.reserve(hold)).cache(),
                factory.get(), new AtomicBoolean(), context.getOrDefault(ClientDelivery.class, null))),
            session -> session.reservation().flatMapMany(decision -> {
                if (decision != Decision.ACCEPTED) {
                    return Flux.error(new ReservationRejected(decision));
                }
                if (session.delivery() != null) {
                    session.delivery().activate();
                }
                return session.execution().output();
            }),
            session -> settle(session, new Outcome.Completed()),
            (session, error) -> settle(session, new Outcome.Failed()),
            session -> settle(session, new Outcome.Cancelled())
        ));
    }

    private Mono<Void> settle(Session session, Outcome outcome) {
        if (!session.finished().compareAndSet(false, true)) {
            return Mono.empty();
        }
        // The same cached result covers cancellation while Redis is still replying.
        return session.reservation().onErrorComplete()
            .filter(decision -> decision == Decision.ACCEPTED)
            .flatMap(ignored -> {
                var snapshot = session.execution().settlement().apply(outcome);
                if (session.delivery() == null) {
                    return reservations.settle(snapshot);
                }
                session.delivery().activate();
                if (outcome instanceof Outcome.Completed) {
                    session.delivery().complete(snapshot);
                    return Mono.empty();
                }
                return session.delivery().close();
            });
    }

    record Execution(Flux<String> output, Function<Outcome, Settlement> settlement) {}

    private record Session(Mono<Decision> reservation, Execution execution, AtomicBoolean finished, ClientDelivery delivery) {}

    private record Meter(long tokens, Pricing pricing, boolean closed) {
        Meter admit(PricedChunk priced, Hold hold) {
            if (closed) {
                return this;
            }
            if (tokens > 0 && !priced.pricing().equals(pricing)) {
                throw new IllegalStateException("Cannot switch pricing after output");
            }
            long added = priced.chunk().tokens();
            if (added <= 0 || added > hold.reservedCredits() / priced.pricing().creditsPerToken() - tokens) {
                throw new IllegalStateException("Output exceeds reserved token budget");
            }
            return new Meter(tokens + added, priced.pricing(), false);
        }
    }

    public record Chunk(String text, long tokens) {}
    public record PricedChunk(Chunk chunk, Pricing pricing) {}

    public static final class ReservationRejected extends RuntimeException {
        private final Decision decision;

        public ReservationRejected(Decision decision) {
            super("Credit reservation rejected: " + decision);
            this.decision = decision;
        }

        public Decision decision() {
            return decision;
        }
    }
}
