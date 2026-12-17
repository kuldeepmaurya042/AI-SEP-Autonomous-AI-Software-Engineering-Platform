package com.aisep.requirements.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BaselineExporterTest {

    @Test
    void cellsThatASpreadsheetWouldEvaluateAreDefused() {
        assertThat(BaselineExporter.safe("=HYPERLINK(\"x\")")).isEqualTo("'=HYPERLINK(\"x\")");
        assertThat(BaselineExporter.safe("+1")).isEqualTo("'+1");
        assertThat(BaselineExporter.safe("@SUM")).isEqualTo("'@SUM");
        assertThat(BaselineExporter.safe("-x")).isEqualTo("'-x");
        assertThat(BaselineExporter.safe("Plain")).isEqualTo("Plain");
        assertThat(BaselineExporter.safe("")).isEmpty();
    }
}
