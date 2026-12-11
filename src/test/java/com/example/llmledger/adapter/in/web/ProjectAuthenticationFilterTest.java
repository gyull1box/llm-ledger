package com.example.llmledger.adapter.in.web;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;

class ProjectAuthenticationFilterTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID OTHER_USER = UUID.randomUUID();
    private static final String TOKEN = "A".repeat(43);
    private static final String OTHER_TOKEN = "B".repeat(43);

    private final WebTestClient client = WebTestClient.bindToRouterFunction(RouterFunctions.route()
        .POST("/v1/chat/analyze", request -> ServerResponse.ok().build())
        .POST("/v1/chat/completions", request -> ServerResponse.ok().build())
        .POST("/v1/chat/privacy/document-preview", request -> ServerResponse.ok().build())
        .POST("/v1/chat/completions/{id}/ack", request -> {
            var principal = (ProjectAuthenticationFilter.Credential) request
                .attribute(ProjectAuthenticationFilter.PRINCIPAL).orElseThrow();
            return ServerResponse.ok().bodyValue(principal.userId().toString());
        })
        .POST("/api/v1/chat/stream", request -> ServerResponse.ok().build())
        .GET("/v1/credits/{userId}", request -> ServerResponse.ok().build())
        .GET("/v1/credits/{userId}/usage", request -> ServerResponse.ok().build())
        .GET("/v1/credits/{userId}/settlements", request -> ServerResponse.ok().build())
        .GET("/v1/credits/{userId}/settlements/{requestId}", request -> ServerResponse.ok().build())
        .GET("/actuator/health", request -> ServerResponse.ok().build())
        .build())
        .webFilter(filter(credential("support", USER, TOKEN), credential("search", OTHER_USER, OTHER_TOKEN)))
        .build();

    @Test
    void protectsAllGatewayRoutesAndLeavesHealthAvailable() {
        for (String path : List.of("/v1/chat/analyze", "/v1/chat/completions", "/api/v1/chat/stream",
                "/v1/chat/privacy/document-preview")) {
            client.post().uri(path).exchange().expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            client.post().uri(path).headers(headers -> headers.setBearerAuth(TOKEN))
                .header("X-User-Id", USER.toString()).exchange().expectStatus().isOk();
        }
        client.get().uri("/v1/credits/{userId}", USER).exchange().expectStatus().isUnauthorized();
        client.get().uri("/v1/credits/{userId}", USER).headers(headers -> headers.setBearerAuth(TOKEN))
            .exchange().expectStatus().isOk();
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    @Test
    void rejectsCrossProjectAccessUnknownTokensAndAmbiguousHeaders() {
        client.post().uri("/v1/chat/completions").headers(headers -> headers.setBearerAuth(TOKEN))
            .header("X-User-Id", OTHER_USER.toString()).exchange().expectStatus().isForbidden();
        client.get().uri("/v1/credits/{userId}", USER).headers(headers -> headers.setBearerAuth(OTHER_TOKEN))
            .exchange().expectStatus().isForbidden();
        client.post().uri("/v1/chat/analyze").headers(headers -> headers.setBearerAuth("Z".repeat(43)))
            .header("X-User-Id", USER.toString()).exchange().expectStatus().isUnauthorized();
        client.post().uri("/v1/chat/analyze").headers(headers -> headers.setBearerAuth(TOKEN))
            .header("X-User-Id", USER.toString(), OTHER_USER.toString()).exchange().expectStatus().isForbidden();
    }

    @Test
    void derivesAckIdentityFromAuthenticatedPrincipal() {
        String path = "/v1/chat/completions/" + UUID.randomUUID() + "/ack";
        client.post().uri(path).exchange().expectStatus().isUnauthorized();
        client.post().uri(path).headers(headers -> headers.setBearerAuth(TOKEN))
            .header("X-User-Id", OTHER_USER.toString()).exchange()
            .expectStatus().isOk().expectBody(String.class).isEqualTo(USER.toString());
    }

    @Test
    void protectsSettlementAndUsageRoutesWithAccountOwnership() {
        String history = "/v1/credits/" + USER + "/settlements";
        for (String path : List.of(history, history + "/" + UUID.randomUUID(), "/v1/credits/" + USER + "/usage")) {
            client.get().uri(path).exchange().expectStatus().isUnauthorized();
            client.get().uri(path).headers(headers -> headers.setBearerAuth(OTHER_TOKEN))
                .exchange().expectStatus().isForbidden();
            client.get().uri(path).headers(headers -> headers.setBearerAuth(TOKEN))
                .exchange().expectStatus().isOk();
        }
    }

    @Test
    void rejectsInvalidCredentialConfigurationAtStartup() {
        assertThrows(IllegalArgumentException.class, () -> filter());
        assertThrows(IllegalArgumentException.class,
            () -> filter(credential("support", USER, TOKEN), credential("search", USER, OTHER_TOKEN)));
        assertThrows(IllegalArgumentException.class,
            () -> filter(credential("support", USER, TOKEN), credential("support", OTHER_USER, TOKEN)));
    }

    private static ProjectAuthenticationFilter filter(ProjectAuthenticationFilter.Credential... credentials) {
        return new ProjectAuthenticationFilter(new ProjectAuthenticationFilter.Properties(List.of(credentials)));
    }

    private static ProjectAuthenticationFilter.Credential credential(String project, UUID user, String token) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return new ProjectAuthenticationFilter.Credential(project, user, HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }
}
