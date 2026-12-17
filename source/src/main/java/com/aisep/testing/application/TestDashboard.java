package com.aisep.testing.application;

import com.aisep.dashboard.spi.Dashboard;
import com.aisep.dashboard.spi.Dashboard.Row;
import com.aisep.dashboard.spi.Dashboard.Status;
import com.aisep.dashboard.spi.Dashboard.VisibleProject;
import com.aisep.access.api.Operation;
import com.aisep.testing.api.TestQuery;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** User panel 6: latest test results of the user's projects (FR-DSH-002, FR-TST-012). */
@Component
class TestDashboard implements Dashboard.UserPanelSource {

    private final TestQuery tests;

    TestDashboard(TestQuery tests) {
        this.tests = tests;
    }

    @Override
    public Operation projectOperation() {
        return Operation.TEST_READ;
    }

    @Override
    public Dashboard.Panel panel(UUID userId, List<VisibleProject> projects) {
        List<Row> rows = new ArrayList<>();
        for (VisibleProject p : projects) {
            List<TestQuery.CaseResult> cases = tests.caseResults(p.id());
            if (cases.isEmpty()) {
                continue;
            }
            long pass = cases.stream().filter(c -> "PASS".equals(c.latestStatus())).count();
            long fail = cases.stream().filter(c -> "FAIL".equals(c.latestStatus())).count();
            long notRun = cases.size() - pass - fail;
            Status status = fail > 0 ? Status.ALERT : notRun > 0 ? Status.WARNING : Status.OK;
            rows.add(new Row(p.label(), pass + " passed, " + fail + " failed, " + notRun + " blocked or not run of " + cases.size() + " cases",
                    status, "/projects/" + p.id() + "/testing"));
        }
        return Dashboard.panel("test-results", "Test results", rows, "No test cases in your projects yet.", 6);
    }
}
