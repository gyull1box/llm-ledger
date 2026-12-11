package com.example.llmledger.application.gateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import reactor.core.publisher.Flux;

public final class PiiGuardService {
    private static final SecretKeySpec APPROVAL_KEY = approvalKey();

    private PiiGuardService() {}

    public static Review review(UUID userId, UUID requestId, String action, ChatInput input) {
        try (var session = new PiiMaskingSession(input)) {
            if (!session.hasSensitiveData()) {
                return null;
            }
            var masked = session.maskedInput();
            var material = new StringBuilder().append(userId).append('\n').append(requestId)
                .append('\n').append(action).append('\n');
            for (var turn : input.messages()) {
                material.append(turn.role()).append(':').append(turn.content().length()).append(':')
                    .append(turn.content());
            }
            var suggestions = new ArrayList<String>();
            if (session.hasType("NAME") || session.hasType("PHONE") || session.hasType("EMAIL")) {
                suggestions.add("같은 고객의 기록을 묶어야 한다면 일관된 고객 가명을 사용하세요.");
            }
            if (session.hasType("RRN") || session.hasType("ACCOUNT")) {
                suggestions.add("본인 확인이나 계좌 대조가 필요하면 내부에서 확인한 뒤 일치 여부나 필요한 집계값을 제공하세요.");
            }
            if (session.hasType("API_KEY")) {
                suggestions.add("인증 문제를 분석할 때는 키 대신 오류 코드와 필요한 권한 범위를 제공하세요.");
            }
            if (session.hasType("ORG") || session.hasType("QUASI")) {
                suggestions.add("서류를 검토할 때는 회사·학교의 실명이나 출생연도와 지역 조합 대신 산업군, 학력 수준, 직무와 성과를 제공하세요.");
            }
            var items = session.placeholders().stream().map(PiiGuardService::reviewItem).toList();
            return new Review(approvalId(material.toString()), masked, suggestions, items);
        }
    }

    private static SecretKeySpec approvalKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new SecretKeySpec(key, "HmacSHA256");
    }

    private static String approvalId(String material) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(APPROVAL_KEY);
            return HexFormat.of().formatHex(mac.doFinal(material.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("HmacSHA256 unavailable", error);
        }
    }

    private static ReviewItem reviewItem(String placeholder) {
        String type = placeholder.substring(1, placeholder.lastIndexOf('_'));
        String hint = switch (type) {
            case "NAME" -> "예: 기존 고객";
            case "PHONE", "EMAIL" -> "예: 회신 완료";
            case "RRN" -> "예: 본인 확인 완료";
            case "ACCOUNT" -> "예: 내부 대조 결과 일치";
            case "API_KEY" -> "예: 인증 오류 401";
            case "ORG" -> "예: 중소 소프트웨어 기업";
            case "QUASI" -> "예: 개발 경력 7년";
            case "ADDRESS" -> "예: 수도권 거주";
            case "ID" -> "예: 내부 인증 완료";
            case "LINK" -> "예: 포트폴리오에 결제 API 프로젝트가 포함됨";
            default -> "작업에 필요한 확인 결과나 집계값";
        };
        var internalResults = switch (type) {
            case "RRN" -> List.of("본인 확인 완료", "본인 확인 불가", "본인 확인 필요");
            case "ACCOUNT" -> List.of("내부 대조 결과 일치", "내부 대조 결과 불일치", "내부 대조 필요");
            case "PHONE", "EMAIL" -> List.of("회신 완료", "회신 없음", "연락 가능 여부 확인 필요");
            default -> List.<String>of();
        };
        return new ReviewItem(placeholder, hint, internalResults);
    }

    public record ReviewItem(String placeholder, String replacementHint, List<String> internalResults) {
        public ReviewItem {
            internalResults = List.copyOf(internalResults);
        }
    }

    public record Review(String approvalId, ChatInput maskedInput, List<String> suggestions, List<ReviewItem> items) {
        public Review {
            suggestions = List.copyOf(suggestions);
            items = List.copyOf(items);
        }
    }

    static Flux<String> protect(ChatInput input, boolean cacheAllowed,
                                BiFunction<ChatInput, Boolean, Flux<String>> execute) {
        return Flux.using(() -> new PiiMaskingSession(input), session ->
            session.restore(execute.apply(session.maskedInput(), cacheAllowed && !session.hasSensitiveData()
                && input.messages().stream().noneMatch(turn -> PiiDetector.PLACEHOLDER.matcher(turn.content()).find()))),
            PiiMaskingSession::close);
    }

    static String fingerprint(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }
}
