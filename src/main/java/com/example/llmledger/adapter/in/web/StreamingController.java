package com.example.llmledger.adapter.in.web;

import com.example.llmledger.application.gateway.Gateway;
import com.example.llmledger.domain.preflight.PromptQuote;
import com.example.llmledger.application.gateway.CompletionExecution;
import com.example.llmledger.application.gateway.ModelQuotePlanner;
import com.example.llmledger.domain.preflight.CostComparison;
import com.example.llmledger.domain.preflight.RoutingOption.Id;
import com.example.llmledger.application.gateway.ChatInput;
import com.example.llmledger.application.gateway.ModelRouter;
import com.example.llmledger.application.gateway.PiiGuardService;
import com.example.llmledger.application.gateway.StreamingSettlement.ReservationRejected;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.example.llmledger.domain.preflight.PromptCompilation;
import com.example.llmledger.domain.preflight.FeedbackType;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@RestController
public final class StreamingController {
    private final Gateway gateway;
    private final CompletionExecution execution;
    private final DeliveryAcknowledgements acknowledgements;
    private final ModelQuotePlanner quotePlanner;
    private final JsonMapper json = JsonMapper.builder().build();

    public StreamingController(Gateway gateway, CompletionExecution execution, DeliveryAcknowledgements acknowledgements,
                               ModelQuotePlanner quotePlanner) {
        this.gateway = gateway;
        this.execution = execution;
        this.acknowledgements = acknowledgements;
        this.quotePlanner = quotePlanner;
    }

    @PostMapping(path = "/api/v1/chat/stream", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(
            @RequestHeader("Idempotency-Key") UUID requestId,
            @RequestHeader("X-User-Id") UUID userId,
            @RequestBody StreamRequest request) {
        if (request.prompt() == null || request.prompt().isBlank() || request.prompt().length() > 8192
                || request.maxTokens() < 1 || request.maxTokens() > 4096) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "prompt and maxTokens (1-4096) are required");
        }

        requirePrivacyApproval(userId, requestId, "legacy:" + request.maxTokens(),
            ChatInput.text(request.prompt()), request.privacyApprovalId());
        return httpErrors(gateway.stream(requestId, userId, requestHash(request), request.prompt(), request.maxTokens()))
            .map(text -> ServerSentEvent.builder(text).build());
    }

    @PostMapping(path = "/v1/chat/completions", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_EVENT_STREAM_VALUE})
    public Mono<ResponseEntity<?>> complete(
            @RequestHeader("Idempotency-Key") UUID requestId,
            @RequestHeader("X-User-Id") UUID userId,
            @RequestHeader(name = "X-Settlement-Mode", required = false) String settlementMode,
            @RequestBody CompletionRequest request, ServerWebExchange exchange) {
        boolean clientAck = "client-ack".equals(settlementMode);
        if (settlementMode != null && (!clientAck || !request.stream())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "client-ack requires a streaming request");
        }
        if (clientAck) {
            if (acknowledgements == null) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Client ACK is unavailable");
            }
            acknowledgements.authorize(exchange);
        }
        if (request.model() == null || request.model().isBlank() || request.messages() == null
                || request.messages().isEmpty() || request.messages().size() > 32
                || request.maxTokens() < 1 || request.maxTokens() > 4096
                || request.messages().stream().anyMatch(StreamingController::invalidTurn)
                || request.messages().stream().mapToLong(turn -> turn.content().length()).sum() > 8192) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid model, messages or max_tokens");
        }

        String completionId = "chatcmpl-" + requestId;
        long created = Instant.now().getEpochSecond();
        String originalHash = request.quoteId() == null && request.selectedOptionId() == null && request.acceptOptimization() == null
            ? hash(json.writeValueAsString(new OriginalCompletionRequest(request.model(), request.messages(),
                request.maxTokens(), request.stream(), request.cache())))
            : hash(json.writeValueAsString(request));
        boolean reviewedExecution = "true".equals(exchange.getRequest().getHeaders().getFirst("X-Optimize-Reviewed"));
        boolean reviewOnly = "true".equals(exchange.getRequest().getHeaders().getFirst("X-Review-Only"));
        String hash = clientAck ? hash("client-ack\n" + originalHash)
            : reviewedExecution ? hash("optimized-review\n" + originalHash) : originalHash;
        var input = new ChatInput(request.messages());
        boolean cache = !Boolean.FALSE.equals(request.cache());
        String privacyAction = json.writeValueAsString(new PrivacyAction(request.model(), request.maxTokens(),
            request.stream(), clientAck, cache, request.quoteId(), request.selectedOptionId(), request.acceptOptimization()));
        String approval = exchange.getRequest().getHeaders().getFirst("X-Privacy-Approval");
        if (!(reviewOnly || reviewedExecution)) {
            requirePrivacyApproval(userId, requestId, privacyAction, input, approval);
            return execute(requestId, userId, hash, request, input, request.maxTokens(), cache, clientAck, completionId, created);
        }
        if (clientAck || request.quoteId() != null || request.selectedOptionId() != null
                || Boolean.TRUE.equals(request.acceptOptimization()) || input.messages().size() != 1
                || !input.messages().getFirst().role().equals("user")) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported review options"));
        }
        String reviewedAction = "structured-preview\n" + privacyAction;
        var review = PiiGuardService.review(userId, requestId, reviewedAction, input, null);
        boolean approvalMissing = review != null && (approval == null
            || PiiGuardService.review(userId, requestId, reviewedAction, input, approval) != null);
        var key = new ReviewKey(userId, requestId, originalHash);
        if (!reviewOnly && !approvalMissing) {
            var saved = previews.remove(key);
            if (saved == null || !saved.expiresAt().isAfter(Instant.now())) {
                return Mono.error(new ResponseStatusException(HttpStatus.CONFLICT, "Review expired"));
            }
            return execute(requestId, userId, hash, request, ChatInput.text(saved.prompt()), saved.cap(),
                cache && review == null, false, completionId, created);
        }
        String prompt = input.messages().getFirst().content();
        return quotePlanner.compile(request.model(), prompt, request.maxTokens()).map(optimization -> {
            var optimized = optimization.result();
            var plannedInput = ChatInput.text(optimized.prompt());
            long credits = execution == null ? gateway.estimateHold(plannedInput, optimized.maxTokens())
                : execution.estimateHold(request.model(), plannedInput, optimized.maxTokens());
            previews.remove(key);
            if (optimized.feedback().stream().noneMatch(f -> switch (f.type()) {
                case BROAD_REQUEST, COST_GUARD -> true;
                default -> false;
            })) {
                if (previews.size() >= 1024) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                previews.put(key, new Preview(optimized.prompt(), optimized.maxTokens(), Instant.now().plusSeconds(300)));
            }
            String message = approvalMissing && approval != null
                ? "이전 승인을 사용할 수 없습니다. 새 미리보기를 확인해 주세요." : null;
            return ResponseEntity.status(review == null ? HttpStatus.OK : HttpStatus.PRECONDITION_REQUIRED)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(new CompletionReview(plannedInput, review, credits, message, optimization.comparison(), optimized.feedback()));
        });
    }

    // Retain only the masked result and approved output cap. Never recompile on approval.
    private record ReviewKey(UUID userId, UUID requestId, String originalHash) {}
    private record Preview(String prompt, int cap, Instant expiresAt) {}
    private final java.util.concurrent.ConcurrentMap<ReviewKey, Preview> previews = new java.util.concurrent.ConcurrentHashMap<>();

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30000)
    void discardExpiredPreviews() {
        var now = Instant.now();
        previews.values().removeIf(saved -> !saved.expiresAt().isAfter(now));
    }

    private Mono<ResponseEntity<?>> execute(UUID requestId, UUID userId, String hash, CompletionRequest request,
                                            ChatInput plannedInput, int maxTokens, boolean cache, boolean clientAck,
                                            String completionId, long created) {
        var command = new CompletionExecution.Command(requestId, userId, hash, request.model(), plannedInput,
            maxTokens, cache, request.quoteId(), request.selectedOptionId(), request.acceptOptimization());
        var modelInput = plannedInput;
        int outputLimit = maxTokens;
        var run = execution == null
            ? Mono.just(new CompletionExecution.Run(request.model(), gateway.stream(requestId, userId, hash, modelInput, outputLimit, cache)))
            : execution.resolve(command);
        return run.onErrorMap(ReservationRejected.class, StreamingController::rejection)
            .onErrorMap(CompletionExecution.InvalidSelection.class,
                error -> new ResponseStatusException(HttpStatus.BAD_REQUEST, error.getMessage()))
            .flatMap(resolved -> clientAck
                ? ackResponse(requestId, userId, completionId, created, resolved)
                : response(request.stream(), completionId, created, resolved));
    }

    private Mono<ResponseEntity<?>> ackResponse(UUID requestId, UUID userId, String completionId, long created,
                                               CompletionExecution.Run run) {
        var terminal = new Completion(completionId, "chat.completion.chunk", created, run.model(),
            List.of(new Choice(0, null, new Delta(null), "stop")));
        var events = acknowledgements.events(requestId, userId, httpErrors(run.output()),
            text -> new Completion(completionId, "chat.completion.chunk", created, run.model(),
                List.of(new Choice(0, null, new Delta(text), null))), terminal);
        return Mono.just(ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body(events));
    }

    private Mono<ResponseEntity<?>> response(boolean stream, String completionId, long created, CompletionExecution.Run run) {
        var output = httpErrors(run.output());
        if (stream) {
            var headers = ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM);
            var events = output.map(text -> event(new Completion(completionId, "chat.completion.chunk",
                    created, run.model(), List.of(new Choice(0, null, new Delta(text), null)))))
                .concatWithValues(event(new Completion(completionId, "chat.completion.chunk",
                    created, run.model(), List.of(new Choice(0, null, new Delta(null), "stop")))),
                    ServerSentEvent.builder("[DONE]").build());
            return Mono.just(headers.body(events));
        }
        return output.collect(StringBuilder::new, StringBuilder::append)
            .map(text -> ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .body(new Completion(completionId, "chat.completion", created, run.model(),
                    List.of(new Choice(0, new ChatInput.Turn("assistant", text.toString()), null, "stop")))));
    }

    private static boolean invalidTurn(ChatInput.Turn turn) {
        return turn == null || turn.role() == null || turn.content() == null || turn.content().isBlank()
            || !List.of("system", "user", "assistant").contains(turn.role());
    }

    private static void requirePrivacyApproval(UUID userId, UUID requestId, String action, ChatInput input,
                                               String approvalId) {
        var review = PiiGuardService.review(userId, requestId, action, input, approvalId);
        if (review != null) {
            throw new PrivacyApprovalRequired(review, approvalId != null);
        }
    }

    @ExceptionHandler(PrivacyApprovalRequired.class)
    public ResponseEntity<PrivacyResponse> privacyApprovalRequired(PrivacyApprovalRequired error) {
        return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).contentType(MediaType.APPLICATION_JSON)
            .cacheControl(org.springframework.http.CacheControl.noStore())
            .body(new PrivacyResponse("privacy_approval_required",
                error.previousApproval
                    ? "이전 승인을 사용할 수 없습니다. 새 미리보기를 확인해 주세요."
                    : "민감정보를 아래와 같이 가명으로 바꿔 처리할까요?",
                error.review, List.of(
                    new PrivacyOption("APPROVE_MASKED", "가명 처리 후 실행"),
                    new PrivacyOption("EDIT_MASKED", "가명본 편집"),
                    new PrivacyOption("EDIT", "작업에 필요한 정보만 남겨 수정"),
                    new PrivacyOption("CANCEL", "실행 취소"))));
    }

    private ServerSentEvent<String> event(Completion completion) {
        return ServerSentEvent.builder(json.writeValueAsString(completion)).build();
    }

    private static Flux<String> httpErrors(Flux<String> output) {
        return output
            .onErrorMap(ReservationRejected.class, StreamingController::rejection)
            .onErrorMap(ModelRouter::isAvailabilityFailure,
                error -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chat models unavailable", error));
    }

    private static ResponseStatusException rejection(ReservationRejected error) {
        return new ResponseStatusException(switch (error.decision()) {
            case INSUFFICIENT -> HttpStatus.PAYMENT_REQUIRED;
            case DUPLICATE, CONFLICT, QUOTE_IN_USE -> HttpStatus.CONFLICT;
            case QUOTE_EXPIRED -> HttpStatus.GONE;
            case UNKNOWN_ACCOUNT -> HttpStatus.NOT_FOUND;
            case ACCEPTED -> HttpStatus.INTERNAL_SERVER_ERROR;
        }, error.getMessage());
    }

    private static String requestHash(StreamRequest request) {
        return hash(request.maxTokens() + "\n" + request.prompt());
    }

    private static String hash(String input) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }

    public record StreamRequest(String prompt, int maxTokens, String privacyApprovalId) {
        public StreamRequest(String prompt, int maxTokens) {
            this(prompt, maxTokens, null);
        }
    }
    private record PrivacyAction(String model, int maxTokens, boolean stream, boolean clientAck, boolean cache,
                                 UUID quoteId, Id optionId, Boolean acceptOptimization) {}
    public record PrivacyResponse(String code, String message, PiiGuardService.Review review,
                                  List<PrivacyOption> options) {}
    public record CompletionReview(ChatInput maskedInput, PiiGuardService.Review review, long estimatedHoldCredits,
                                   String message,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) CostComparison costComparison,
                                   List<PromptQuote.Feedback> feedback) {
        @JsonProperty("displayTags")
        public java.util.Map<String, String> displayTags() {
            boolean remote = feedback.stream().anyMatch(f -> f.type() == FeedbackType.COMPILER_SOURCE
                && f.message().equals("GEMINI"));
            var transport = remote && review != null ? review.maskedInput() : maskedInput;
            return PromptCompilation.displayTags(transport.messages().getFirst().content());
        }
    }

    public record PrivacyOption(String id, String label) {}

    private static final class PrivacyApprovalRequired extends RuntimeException {
        private final PiiGuardService.Review review;
        private final boolean previousApproval;

        private PrivacyApprovalRequired(PiiGuardService.Review review, boolean previousApproval) {
            this.review = review;
            this.previousApproval = previousApproval;
        }
    }
    public record CompletionRequest(String model, List<ChatInput.Turn> messages,
                                    @JsonProperty("max_tokens") int maxTokens, boolean stream, Boolean cache,
                                    UUID quoteId, Id selectedOptionId, Boolean acceptOptimization) {}
    private record OriginalCompletionRequest(String model, List<ChatInput.Turn> messages,
                                             @JsonProperty("max_tokens") int maxTokens, boolean stream, Boolean cache) {}
    public record Completion(String id, String object, long created, String model, List<Choice> choices) {}
    public record Choice(int index, ChatInput.Turn message, Delta delta,
                         @JsonProperty("finish_reason") String finishReason) {}
    public record Delta(String content) {}
}
