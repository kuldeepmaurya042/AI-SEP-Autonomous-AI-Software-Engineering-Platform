package com.aisep.requirements.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class RequirementDomainTest {

    @Test
    @Tag("FR-REQ-025")
    void equivalentQuestionsAreRecognisedAndDifferentOnesAreNot() {
        assertThat(QuestionSimilarity.equivalent("What is the expected number of concurrent users?",
                "How many concurrent users are expected?")).isTrue();
        assertThat(QuestionSimilarity.equivalent("Which database should the system use?",
                "Which database will be used by the system")).isTrue();
        assertThat(QuestionSimilarity.equivalent("Must invoices be archived for ten years?",
                "Are invoices archived for 10 years?")).as("different number words").isFalse();
        assertThat(QuestionSimilarity.equivalent("What is the expected number of concurrent users?",
                "What is the backup retention period?")).isFalse();
        assertThat(QuestionSimilarity.similarity("Résumé uploads?", "resume upload")).isEqualTo(1.0);
        assertThat(QuestionSimilarity.stem("payments")).isEqualTo("payment");
        assertThat(QuestionSimilarity.stem("policies")).isEqualTo("policy");
        assertThat(QuestionSimilarity.stem("processing")).isEqualTo("process");
        assertThat(QuestionSimilarity.stem("used")).isEqualTo(QuestionSimilarity.stem("use"));
        assertThat(QuestionSimilarity.stem("access")).isEqualTo("access");
        assertThat(QuestionSimilarity.similarity("the", "a")).isEqualTo(1.0);
    }

    @Test
    @Tag("FR-REQ-003")
    void keysCarryTheTypePrefixAndAPaddedNumber() {
        assertThat(RequirementType.FUNCTIONAL.key(7)).isEqualTo("FR-007");
        assertThat(RequirementType.NON_FUNCTIONAL.key(12)).isEqualTo("NFR-012");
        assertThat(RequirementType.DATA.key(1234)).isEqualTo("DATA-1234");
        assertThat(GapCategory.values()).hasSize(12);
        assertThat(AnalysisLens.values()).hasSize(4);
    }

    @Test
    @Tag("FR-REQ-031")
    void theBaselineHashDependsOnContentNotOrder() {
        var a = List.of(new BaselineHash.Item("FR-001", "v1"), new BaselineHash.Item("FR-002", "v2"));
        var b = List.of(new BaselineHash.Item("FR-002", "v2"), new BaselineHash.Item("FR-001", "v1"));
        assertThat(BaselineHash.of(a, "[]")).isEqualTo(BaselineHash.of(b, "[]")).hasSize(64);
        assertThat(BaselineHash.of(a, "[]")).isNotEqualTo(BaselineHash.of(a, "[{}]"));
        assertThat(BaselineHash.of(a, "[]")).isNotEqualTo(BaselineHash.of(List.of(new BaselineHash.Item("FR-001", "v3"),
                new BaselineHash.Item("FR-002", "v2")), "[]"));
    }
}
