package com.example.llmledger.adapter.in.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(prefix = "gateway.authentication", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ProjectAuthenticationFilter.Properties.class)
class ProjectAuthenticationFilter implements WebFilter {
    static final String PRINCIPAL = ProjectAuthenticationFilter.class.getName();
    private static final PathPattern ACK =
        PathPatternParser.defaultInstance.parse("/v1/chat/completions/{requestId}/ack");
    private static final String USER_HEADER = "X-User-Id";
    private static final PathPattern CREDITS =
        PathPatternParser.defaultInstance.parse("/v1/credits/{userId}");
    private static final List<PathPattern> ACCOUNT_SUBROUTES = List.of(
        "/v1/credits/{userId}/settlements",
        "/v1/credits/{userId}/settlements/{requestId}",
        "/v1/credits/{userId}/usage"
    ).stream().map(PathPatternParser.defaultInstance::parse).toList();
    private static final List<PathPattern> CHAT = List.of("/v1/chat/analyze", "/v1/chat/completions",
        "/api/v1/chat/stream", "/v1/chat/privacy/document-preview")
        .stream().map(PathPatternParser.defaultInstance::parse).toList();

    private final Map<String, Credential> credentials;

    ProjectAuthenticationFilter(Properties properties) {
        if (properties.credentials() == null || properties.credentials().isEmpty()) {
            throw new IllegalArgumentException("Authentication requires at least one credential");
        }
        Map<String, Credential> byDigest = new HashMap<>();
        Map<UUID, String> projectByUser = new HashMap<>();
        for (Credential credential : properties.credentials()) {
            if (credential.projectId() == null || credential.projectId().isBlank() || credential.userId() == null
                || credential.tokenSha256() == null || !credential.tokenSha256().matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid project authentication credential");
            }
            if (byDigest.putIfAbsent(credential.tokenSha256(), credential) != null) {
                throw new IllegalArgumentException("Duplicate project authentication token");
            }
            String owner = projectByUser.putIfAbsent(credential.userId(), credential.projectId());
            if (owner != null && !owner.equals(credential.projectId())) {
                throw new IllegalArgumentException("A gateway user must belong to one project");
            }
        }
        credentials = Map.copyOf(byDigest);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        PathContainer path = exchange.getRequest().getPath().pathWithinApplication();
        var credit = CREDITS.matchAndExtract(path);
        if (credit == null) {
            credit = ACCOUNT_SUBROUTES.stream().map(pattern -> pattern.matchAndExtract(path))
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        }
        boolean ack = ACK.matches(path);
        if (!ack && credit == null && CHAT.stream().noneMatch(pattern -> pattern.matches(path))) {
            return chain.filter(exchange);
        }

        HttpHeaders headers = exchange.getRequest().getHeaders();
        String authorization = singleHeader(headers, HttpHeaders.AUTHORIZATION);
        Credential credential = authenticate(authorization);
        if (credential == null) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            return exchange.getResponse().setComplete();
        }

        String userId = credit == null ? singleHeader(headers, USER_HEADER) : credit.getUriVariables().get("userId");
        if (!ack && (userId == null || !credential.userId().toString().equalsIgnoreCase(userId))) {
            exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
            return exchange.getResponse().setComplete();
        }
        exchange.getAttributes().put(PRINCIPAL, credential);
        return chain.filter(exchange);
    }

    private Credential authenticate(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authorization.substring(7);
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            return null;
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return credentials.get(HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static String singleHeader(HttpHeaders headers, String name) {
        var values = headers.get(name);
        return values != null && values.size() == 1 ? values.getFirst() : null;
    }

    @ConfigurationProperties("gateway.authentication")
    public record Properties(List<Credential> credentials) {}

    public record Credential(String projectId, UUID userId, String tokenSha256) {}
}
