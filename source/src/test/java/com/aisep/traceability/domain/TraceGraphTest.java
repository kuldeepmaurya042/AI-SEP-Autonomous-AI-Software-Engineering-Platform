package com.aisep.traceability.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.aisep.traceability.api.TraceQuery.Matrix;
import com.aisep.traceability.api.TraceQuery.MatrixRow;
import com.aisep.traceability.spi.TraceSource.Link;
import com.aisep.traceability.spi.TraceSource.Node;

class TraceGraphTest {

    @Test
    @Tag("DATA-11")
    void followsLinksAcrossModules() {
        List<Link> links = List.of(
                new Link("REQUIREMENT", "FR-1", "BASELINE", "1", "IN_BASELINE", ""),
                new Link("REQUIREMENT", "FR-2", "BASELINE", "1", "IN_BASELINE", ""),
                new Link("ADR", "ADR-001", "REQUIREMENT", "FR-1", "ADDRESSES", ""),
                new Link("ARCHITECTURE", "SYSTEM_CONTEXT", "REQUIREMENT", "FR-1", "DESIGNS", ""),
                new Link("TASK", "T-1", "REQUIREMENT", "FR-1", "IMPLEMENTS", ""),
                new Link("TASK", "T-1", "JOB", "job-1", "RUN_AS", ""),
                new Link("COMMIT", "0123456789abcdef0123", "JOB", "job-1", "MADE_BY", ""),
                new Link("TEST_CASE", "TC-0001", "REQUIREMENT", "FR-1", "VERIFIES", ""),
                new Link("TEST_CASE", "TC-0002", "REQUIREMENT", "FR-10", "VERIFIES", ""),
                new Link("DEFECT", "DEF-001", "TEST_CASE", "TC-0001", "CONCERNS", ""),
                new Link("FINDING", "SF-001", "REQUIREMENT", "FR-1", "THREATENS", ""),
                new Link("DOCUMENT_VERSION", "SHOP-SRS-001 v1", "BASELINE", "1", "BUILT_ON", ""));
        List<Node> nodes = List.of(new Node("REQUIREMENT", "FR-1", "Search", "Functional"),
                new Node("REQUIREMENT", "FR-10", "Pay", "Functional"), new Node("REQUIREMENT", "FR-2", "Sign in", "Functional"),
                new Node("TEST_CASE", "TC-0001", "Search works", "PASS"), new Node("TEST_CASE", "TC-0002", "Pay", "FAIL"),
                new Node("ADR", "ADR-001", "Monolith", "ACCEPTED"));
        Matrix m = new TraceGraph(links, nodes).matrix();
        assertThat(m.rows()).extracting(MatrixRow::requirement).containsExactly("FR-1", "FR-2", "FR-10");
        MatrixRow fr1 = m.rows().getFirst();
        assertThat(fr1.design()).containsExactly("ADR-001 Monolith", "SYSTEM_CONTEXT");
        assertThat(fr1.tasks()).containsExactly("T-1");
        assertThat(fr1.commits()).containsExactly("0123456789ab");
        assertThat(fr1.results()).containsExactly("TC-0001 PASS");
        assertThat(fr1.defects()).containsExactly("DEF-001");
        assertThat(fr1.findings()).containsExactly("SF-001");
        assertThat(fr1.documents()).containsExactly("SHOP-SRS-001 v1");
        assertThat(m.rows().get(1).testCases()).isEmpty();
        assertThat(m.coverage().requirements()).isEqualTo(3);
        assertThat(m.coverage().withDesign()).isEqualTo(1);
        assertThat(m.coverage().withTests()).isEqualTo(2);
        assertThat(m.coverage().passing()).isEqualTo(1);
        assertThat(m.coverage().withDocuments()).as("FR-10 is not in the baseline").isEqualTo(2);
        assertThat(m.coverage().links()).isEqualTo(links.size());
        assertThat(m.version()).isEqualTo(new TraceGraph(links, nodes).matrix().version());
    }

    @Test
    void naturalOrder() {
        assertThat(TraceGraph.naturalCompare("FR-2", "FR-10")).isNegative();
        assertThat(TraceGraph.naturalCompare("FR-010", "FR-10")).isZero();
        assertThat(TraceGraph.naturalCompare("FR-1", "NFR-1")).isNegative();
        assertThat(TraceGraph.naturalCompare("A", "AB")).isNegative();
    }
}
