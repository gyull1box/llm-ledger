package com.example.llmledger.adapter.in.web;

import com.example.llmledger.adapter.out.llm.LocalDocumentPrivacyModel;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

@RestController
public final class DocumentPrivacyController {
    private final LocalDocumentPrivacyModel model;

    public DocumentPrivacyController(LocalDocumentPrivacyModel model) {
        this.model = model;
    }

    @PostMapping("/v1/chat/privacy/document-preview")
    public Mono<ResponseEntity<Preview>> preview(@RequestHeader("X-User-Id") UUID userId, @RequestBody Draft draft) {
        if (draft.text() == null || draft.text().isBlank() || draft.text().length() > 8192) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Document text must contain 1-8192 characters");
        }
        return model.preview(draft.text())
            .map(text -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Preview(text)))
            .onErrorMap(error -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Local document privacy review unavailable"));
    }

    public record Draft(String text) {}
    public record Preview(String text) {}
}
