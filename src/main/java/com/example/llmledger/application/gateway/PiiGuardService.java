package com.example.llmledger.application.gateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import reactor.core.publisher.Flux;

public final class PiiGuardService {
    private static final SecretKeySpec APPROVAL_KEY = approvalKey();
    private static final long APPROVAL_TTL_SECONDS = 300;
    private static final Pattern APPROVAL_FORMAT = Pattern.compile("([0-9]{1,12})\\.[a-f0-9]{64}");

    private PiiGuardService() {}

    public static Review review(UUID userId, UUID requestId, String action, ChatInput input, String suppliedApproval) {
        return review(userId, requestId, action, input, suppliedApproval, Instant.now());
    }

    static Review review(UUID userId, UUID requestId, String action, ChatInput input, String suppliedApproval, Instant now) {
        try (var session = new PiiMaskingSession(input, true)) {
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
            String approvalMaterial = material.toString();
            if (validApproval(suppliedApproval, approvalMaterial, now.getEpochSecond())) {
                return null;
            }
            long expiresAt = now.getEpochSecond() + APPROVAL_TTL_SECONDS;
            var suggestions = new ArrayList<String>();
            if (session.hasType("PASSWORD") || session.hasType("HOST")) {
                suggestions.add("접속 정보는 가명으로 유지하고 연결 시점과 오류 메시지를 제공하세요.");
            } else if (session.hasType("NAME") || session.hasType("PHONE") || session.hasType("EMAIL")) {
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
            return new Review(approvalId(approvalMaterial, expiresAt), Instant.ofEpochSecond(expiresAt),
                masked, suggestions, items);
        }
    }

    private static SecretKeySpec approvalKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new SecretKeySpec(key, "HmacSHA256");
    }

    private static boolean validApproval(String suppliedApproval, String material, long now) {
        if (suppliedApproval == null) {
            return false;
        }
        var match = APPROVAL_FORMAT.matcher(suppliedApproval);
        if (!match.matches()) {
            return false;
        }
        long expiry = Long.parseLong(match.group(1));
        return expiry > now && expiry <= now + APPROVAL_TTL_SECONDS && MessageDigest.isEqual(
            approvalId(material, expiry).getBytes(StandardCharsets.US_ASCII),
            suppliedApproval.getBytes(StandardCharsets.US_ASCII));
    }

    private static String approvalId(String material, long expiresAt) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(APPROVAL_KEY);
            byte[] signed = mac.doFinal((expiresAt + "\n" + material).getBytes(StandardCharsets.UTF_8));
            return expiresAt + "." + HexFormat.of().formatHex(signed);
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("HmacSHA256 unavailable", error);
        }
    }

    private static ReviewItem reviewItem(String placeholder) {
        String type = placeholder.startsWith("[") ? "UNKNOWN" : placeholder.substring(1, placeholder.lastIndexOf('_'));
        String hint = switch (type) {
            case "NAME" -> "예: 기존 고객";
            case "PHONE", "EMAIL" -> "예: 회신 완료";
            case "RRN" -> "예: 본인 확인 완료";
            case "ACCOUNT" -> "예: 내부 대조 결과 일치";
            case "API_KEY" -> "예: 인증 오류 401";
            case "PASSWORD" -> "예: 인증 성공 여부";
            case "HOST" -> "예: 내부 Redis 서버";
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

    public record Review(String approvalId, Instant expiresAt, ChatInput maskedInput, List<String> suggestions,
                         List<ReviewItem> items) {
        public Review {
            suggestions = List.copyOf(suggestions);
            items = List.copyOf(items);
        }
    }

    static Flux<String> protect(ChatInput input, boolean cacheAllowed,
                                BiFunction<ChatInput, Boolean, Flux<String>> execute) {
        return Flux.using(() -> new PiiMaskingSession(input, true), session ->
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
