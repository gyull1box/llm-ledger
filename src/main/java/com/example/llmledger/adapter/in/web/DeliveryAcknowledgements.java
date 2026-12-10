package com.example.llmledger.adapter.in.web;

import com.example.llmledger.adapter.out.redis.RedisDeliveryReceipts;
import com.example.llmledger.application.gateway.ClientDelivery;
import com.example.llmledger.domain.settlement.Settlement;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@RestController
final class DeliveryAcknowledgements {
    private static final Duration WINDOW_POLL = Duration.ofMillis(50);

    private final RedisDeliveryReceipts receipts;
    private final Set<String> projects;
    private final JsonMapper json = JsonMapper.builder().build();

    DeliveryAcknowledgements(RedisDeliveryReceipts receipts,
                             @Value("${gateway.settlement.ack-projects:}") String projects) {
        this.receipts = receipts;
        this.projects = Arrays.stream(projects.split(",")).map(String::strip).filter(project -> !project.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
    }

    ProjectAuthenticationFilter.Credential authorize(ServerWebExchange exchange) {
        ProjectAuthenticationFilter.Credential principal = exchange.getAttribute(ProjectAuthenticationFilter.PRINCIPAL);
        if (principal == null || !projects.contains(principal.projectId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Client ACK is unavailable for this project");
        }
        return principal;
    }

    @PostMapping("/v1/chat/completions/{requestId}/ack")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    Mono<Void> acknowledge(@PathVariable UUID requestId, @RequestBody Acknowledgement acknowledgement,
                           ServerWebExchange exchange) {
        var principal = authorize(exchange);
        return receipts.acknowledge(requestId, principal.userId(), acknowledgement.sequence(), acknowledgement.receipt())
            .flatMap(result -> switch (result) {
                case ACCEPTED, FINAL, DUPLICATE -> Mono.empty();
                case INVALID -> Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid receipt"));
                case INACTIVE -> Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "ACK stream unavailable"));
            });
    }

    Flux<ServerSentEvent<String>> events(UUID requestId, UUID userId, Flux<String> output,
                                        Function<String, StreamingController.Completion> chunk,
                                        StreamingController.Completion terminal) {
        return Flux.usingWhen(Mono.fromSupplier(() -> new ClientDelivery(() -> receipts.close(requestId, userId))),
            delivery -> output.concatMap(text -> event(delivery.snapshot(false), chunk.apply(text), false), 0)
                .concatWith(Mono.defer(() -> event(delivery.snapshot(true), terminal, true)))
                .concatWithValues(ServerSentEvent.builder("[DONE]").build())
                .contextWrite(context -> context.put(ClientDelivery.class, delivery)),
            ClientDelivery::close, (delivery, error) -> delivery.close(), ClientDelivery::close);
    }

    private Mono<ServerSentEvent<String>> event(Settlement snapshot, StreamingController.Completion completion,
                                                boolean terminal) {
        if (snapshot == null) {
            return Mono.error(new IllegalStateException("ACK stream emitted without a usage snapshot"));
        }
        return receipts.issue(snapshot, terminal).flatMap(issue -> switch (issue) {
            case RedisDeliveryReceipts.Issue.Issued issued -> {
                var receipt = issued.receipt();
                ObjectNode event = json.valueToTree(completion);
                event.put("sequence", receipt.sequence());
                event.put("receipt", receipt.receipt());
                yield Mono.just(ServerSentEvent.builder(json.writeValueAsString(event)).build());
            }
            case RedisDeliveryReceipts.Issue.WindowFull ignored -> Mono.empty();
            case RedisDeliveryReceipts.Issue.Inactive ignored ->
                Mono.error(new ResponseStatusException(HttpStatus.GONE, "ACK stream expired"));
        }).repeatWhenEmpty(retries -> retries.delayElements(WINDOW_POLL));
    }

    record Acknowledgement(long sequence, String receipt) {}
}
