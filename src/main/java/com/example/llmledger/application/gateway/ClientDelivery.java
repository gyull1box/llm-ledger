package com.example.llmledger.application.gateway;

import com.example.llmledger.domain.settlement.Settlement;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import reactor.core.publisher.Mono;

public final class ClientDelivery {
    private final AtomicBoolean active = new AtomicBoolean();
    private final AtomicReference<Settlement> output = new AtomicReference<>();
    private final AtomicReference<Settlement> completion = new AtomicReference<>();

    private final Supplier<Mono<Void>> closeWindow;

    public ClientDelivery(Supplier<Mono<Void>> closeWindow) {
        this.closeWindow = closeWindow;
    }

    public Mono<Void> close() {
        return Mono.defer(() -> active.get() ? closeWindow.get() : Mono.empty());
    }

    void activate() {
        active.set(true);
    }

    void output(Settlement snapshot) {
        output.set(snapshot);
    }

    void complete(Settlement snapshot) {
        completion.set(snapshot);
    }

    public Settlement snapshot(boolean terminal) {
        return (terminal ? completion : output).get();
    }
}
