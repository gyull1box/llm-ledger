package com.example.llmledger.application.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.llmledger.application.gateway.DocumentPrivacy.Candidate;
import com.example.llmledger.application.gateway.DocumentPrivacy.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

class DocumentPrivacyTest {
    @Test
    void changesOnlyExactEntityMentionsAndPreservesAnalysisValues() {
        String draft = DocumentPrivacy.prepare("""
            이력서를 검토해줘.
            연락처 hr@example.org
            한빛소프트에서 7년 근무했고, 한빛소프트의 전환율을 18% 높였다.
            """);
        assertEquals("""
            이력서를 검토해줘.
            연락처 <EMAIL_1>
            가상회사1에서 7년 근무했고, 가상회사1의 전환율을 18% 높였다.
            """, DocumentPrivacy.apply(draft, List.of(
                new Candidate("한빛소프트", Kind.COMPANY),
                new Candidate("문서에 없는 회사", Kind.COMPANY))));
        assertEquals(draft, DocumentPrivacy.apply(draft, List.of()));
    }

    @Test
    void rejectsNumericAndConflictingSuggestions() {
        assertThrows(IllegalArgumentException.class, () ->
            DocumentPrivacy.apply("매출 120억원", List.of(new Candidate("120억원", Kind.RARE_DETAIL))));
        assertThrows(IllegalArgumentException.class, () -> DocumentPrivacy.apply("한빛", List.of(
            new Candidate("한빛", Kind.COMPANY), new Candidate("한빛", Kind.SCHOOL))));
    }
}
