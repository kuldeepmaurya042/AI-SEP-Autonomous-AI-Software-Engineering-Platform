package com.aisep.documents.domain;

import static com.aisep.access.api.Capability.ARCHITECT;
import static com.aisep.access.api.Capability.DOCUMENTATION;
import static com.aisep.access.api.Capability.SECURITY_TESTER;
import static com.aisep.access.api.Capability.TESTER;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import com.aisep.access.api.Capability;

/**
 * The 24 document types (spec §15, FR-DGN-001; the list approved for v1 is decision D-174). Each
 * type names its sections, the datasets each section is built from, whether a section takes
 * narrative written from those records, the capabilities allowed to generate it and the formats it
 * defines. Documentation may generate every type.
 */
public enum DocumentType {

    BRD("BRD", "Business Requirements Document", Set.of(), "requirements.functional", false, List.of(
            intro(),
            section("context", "Business context", true, "project.overview", "requirements.summary"),
            section("requirements", "Business requirements", true, "requirements.functional"),
            section("constraints", "Constraints", false, "requirements.constraints", "registers.constraints"),
            section("assumptions", "Assumptions", false, "registers.assumptions"),
            section("risks", "Business risks", false, "registers.risks"),
            section("open-issues", "Open issues", false, "registers.open_issues"))),

    SRS("SRS", "Software Requirements Specification", Set.of(ARCHITECT), "requirements.baseline", false, List.of(
            intro(),
            section("overview", "Overall description", true, "project.overview", "requirements.summary"),
            section("functional", "Functional requirements", false, "requirements.functional"),
            section("non-functional", "Non-functional requirements", false, "requirements.nonfunctional"),
            section("interfaces", "External interface requirements", false, "requirements.interfaces"),
            section("data", "Data requirements", false, "requirements.data"),
            section("constraints", "Design constraints", false, "requirements.constraints"),
            section("assumptions", "Assumptions and open issues", false, "registers.assumptions", "registers.open_issues"),
            appendix("changes", "Change history", "requirements.change_requests"))),

    SDD("SDD", "Software Design Description", Set.of(ARCHITECT), null, false, List.of(
            intro(),
            section("context", "System context", true, "architecture.system_context"),
            section("overview", "Architecture overview", true, "architecture.architecture_overview"),
            section("components", "Component design", true, "architecture.component_design", "architecture.module_structure"),
            section("data", "Data design", true, "architecture.data_model"),
            section("interactions", "Key interactions", true, "architecture.sequence_flows"),
            section("deployment", "Deployment architecture", true, "architecture.deployment_architecture"),
            section("security", "Security architecture", true, "architecture.security_architecture"),
            section("integration", "Integration design", true, "architecture.integration_design"),
            section("quality", "Performance, scalability and availability", true, "architecture.non_functional_design"),
            section("technology", "Technology stack", true, "architecture.technology_stack"),
            section("operations", "Error handling, logging and monitoring", true, "architecture.operations_design"),
            section("decisions", "Design decisions", false, "architecture.adrs"),
            section("implementation", "Implementation baseline", false, "scm.repository"),
            appendix("traceability", "Requirements traceability", "traceability.matrix"))),

    ADR("ADR", "Architecture Decision Records", Set.of(ARCHITECT), "architecture.adrs", false, List.of(
            intro(),
            section("decisions", "Decisions", false, "architecture.adrs"),
            section("changes", "Architecture change requests", false, "architecture.change_requests"))),

    DB_DESIGN("DBD", "Database Design", Set.of(ARCHITECT), "requirements.data", false, List.of(
            intro(),
            section("data-requirements", "Data requirements", false, "requirements.data"),
            section("model", "Logical data model", true, "architecture.data_model"),
            section("physical", "Physical database design", true, "architecture.database_design"))),

    API_DOC("API", "API Documentation", Set.of(ARCHITECT), "requirements.interfaces", false, List.of(
            intro(),
            section("interfaces", "Interface requirements", false, "requirements.interfaces"),
            section("api", "API design", true, "architecture.api_design"),
            section("integration", "Integrations", true, "architecture.integration_design"))),

    PROJECT_PLAN("PP", "Project Plan", Set.of(), "orchestration.plan", false, List.of(
            intro(),
            section("overview", "Project overview", true, "project.overview"),
            section("plan", "Work breakdown", false, "orchestration.plan"),
            section("implementation", "Implementation plan", false, "orchestration.implementation_plan"),
            section("progress", "Progress", false, "orchestration.progress"),
            section("risks", "Risks", false, "registers.risks"))),

    RTM("RTM", "Requirements Traceability Matrix", Set.of(), "traceability.matrix", false, List.of(
            intro(),
            section("coverage", "Coverage", false, "traceability.coverage"),
            section("matrix", "Traceability matrix", false, "traceability.matrix"))),

    TEST_PLAN("STP", "Software Test Plan", Set.of(TESTER), "testing.cases", false, List.of(
            intro(),
            section("plans", "Test plans, objectives and scope", true, "testing.plans"),
            section("coverage", "Requirements in scope", false, "testing.coverage"),
            section("cases", "Test cases", false, "testing.cases"),
            section("environments", "Test suites and environments", false, "testing.suites"),
            section("criteria", "Entry and exit criteria", true, "testing.plans"))),

    TEST_CASE_SPEC("TCS", "Test Case Specification", Set.of(TESTER), "testing.cases", false, List.of(
            intro(),
            section("index", "Test case index", false, "testing.cases"),
            section("specifications", "Test case specifications", false, "testing.case_specs"))),

    TEST_EXECUTION_REPORT("TER", "Test Execution Report", Set.of(TESTER), "testing.executions", false, List.of(
            intro(),
            section("baseline", "Tested build", false, "scm.repository"),
            section("runs", "Sandbox runs", false, "execution.runs"),
            section("executions", "Test executions", false, "testing.executions"))),

    TEST_SUMMARY_REPORT("TSR", "Test Summary Report", Set.of(TESTER), "testing.coverage", true, List.of(
            intro(),
            section("summary", "Results summary", true, "testing.summary"),
            section("failures", "Failed and blocked tests", false, "testing.failures"),
            section("coverage", "Requirements coverage", false, "testing.coverage"),
            section("defects", "Defects", false, "defects.summary"),
            section("heuristic", "AI heuristic observations (not test evidence)", false, "testing.ai_heuristic"))),

    PERFORMANCE_TEST_REPORT("PTR", "Performance Test Report", Set.of(TESTER), "testing.performance", false, List.of(
            intro(),
            section("targets", "Non-functional requirements", false, "requirements.nonfunctional"),
            section("results", "Measurements against targets", true, "testing.performance"))),

    DEFECT_REPORT("DR", "Defect Report", Set.of(TESTER), "defects.list", false, List.of(
            intro(),
            section("summary", "Summary", true, "defects.summary"),
            section("defects", "Defects", false, "defects.list"))),

    SECURITY_ASSESSMENT("SAR", "Security Assessment Report", Set.of(SECURITY_TESTER), "security.findings", true, List.of(
            intro(),
            section("summary", "Summary", true, "security.summary"),
            section("scope", "Scope and authorization", false, "security.scope"),
            section("architecture", "Security architecture", false, "architecture.security_architecture"),
            section("threats", "Threat model", false, "security.threat_model"),
            section("scans", "Scans", false, "security.scans"),
            section("findings", "Findings", false, "security.findings"))),

    RISK_ASSESSMENT("RA", "Risk Assessment", Set.of(SECURITY_TESTER), "registers.risks", false, List.of(
            intro(),
            section("register", "Risk register", true, "registers.risks"),
            section("threats", "Threats", false, "security.threat_model"),
            section("findings", "Open security findings", false, "security.open_findings"),
            section("defects", "Open defects", false, "defects.open"))),

    USER_MANUAL("UM", "User Manual", Set.of(), null, false, List.of(
            intro(),
            section("overview", "Product overview", true, "project.overview", "architecture.system_context"),
            section("features", "Features", true, "requirements.functional"),
            section("interfaces", "Interfaces", true, "architecture.api_design"))),

    ADMIN_MANUAL("AM", "Administrator Manual", Set.of(), null, false, List.of(
            intro(),
            section("deployment", "System layout", true, "architecture.deployment_architecture"),
            section("security", "Security administration", true, "architecture.security_architecture"),
            section("operations", "Monitoring and logging", true, "architecture.operations_design"),
            section("commands", "Build and test commands", false, "project.commands"))),

    INSTALL_GUIDE("IDG", "Installation & Deployment Guide", Set.of(), null, false, List.of(
            intro(),
            section("prerequisites", "Prerequisites and technology stack", true, "architecture.technology_stack"),
            section("deployment", "Deployment architecture", true, "architecture.deployment_architecture"),
            section("source", "Source", false, "scm.repository"),
            section("build", "Build and test", false, "project.commands"))),

    BACKUP_RECOVERY("BRM", "Backup & Recovery Manual", Set.of(), null, false, List.of(
            intro(),
            section("data", "Data stores", true, "architecture.database_design"),
            section("deployment", "Deployment and availability", true, "architecture.deployment_architecture",
                    "architecture.non_functional_design"),
            section("procedures", "Backup and restore procedures", true, "architecture.operations_design"))),

    OPS_RUNBOOK("ORB", "Operations Runbook", Set.of(), null, false, List.of(
            intro(),
            section("system", "System overview", true, "architecture.deployment_architecture"),
            section("monitoring", "Monitoring, logging and alerts", true, "architecture.operations_design"),
            section("capacity", "Capacity and performance", true, "architecture.non_functional_design"),
            section("known", "Known issues", false, "defects.open", "security.open_findings"),
            section("commands", "Build and test commands", false, "project.commands"))),

    RELEASE_NOTES("RN", "Release Notes", Set.of(), "scm.commits", true, List.of(
            intro(),
            section("release", "Release", true, "scm.repository", "orchestration.delivery"),
            section("scope", "Delivered requirements", false, "requirements.baseline"),
            section("changes", "Changes", false, "scm.commits"),
            section("known", "Known issues", false, "defects.open", "security.open_findings"))),

    CHANGE_LOG("CL", "Change Log", Set.of(), "scm.commits", false, List.of(
            intro(),
            section("commits", "Commits", false, "scm.commits"),
            section("merges", "Pull requests", false, "scm.pull_requests"),
            section("requirement-changes", "Requirement change requests", false, "requirements.change_requests"),
            section("architecture-changes", "Architecture change requests", false, "architecture.change_requests"))),

    PROJECT_STATUS_REPORT("PSR", "Project Status Report", Set.of(), "orchestration.plan", true, List.of(
            intro(),
            section("status", "Status", true, "orchestration.progress"),
            section("tasks", "Tasks", false, "orchestration.plan"),
            section("testing", "Testing", false, "testing.summary"),
            section("defects", "Defects", false, "defects.summary"),
            section("security", "Security", false, "security.summary"),
            section("documents", "Documents", false, "documents.register")));

    /**
     * A section.
     *
     * @param prose true when narrative written from the section's datasets may be added (BR-33)
     * @param standardText platform text built only from project metadata ({project}, {title})
     */
    public record Section(String key, String title, List<String> datasets, boolean prose, boolean appendix,
            @Nullable String standardText) {}

    private final String abbreviation;
    private final String title;
    private final Set<Capability> capabilities;
    private final @Nullable String primaryDataset;
    private final boolean slides;
    private final List<Section> sections;

    DocumentType(String abbreviation, String title, Set<Capability> specialists, @Nullable String primaryDataset,
            boolean slides, List<Section> sections) {
        this.abbreviation = abbreviation;
        this.title = title;
        EnumSet<Capability> caps = EnumSet.of(DOCUMENTATION);
        caps.addAll(specialists);
        this.capabilities = Set.copyOf(caps);
        this.primaryDataset = primaryDataset;
        this.slides = slides;
        this.sections = List.copyOf(sections);
    }

    private static Section intro() {
        return new Section("introduction", "Introduction", List.of("project.overview"), false, false,
                "This {title} belongs to the project {project}. It was generated by AI-SEP from the project's stored "
                        + "records only; each section names the records it is built from. Narrative passages were written "
                        + "from the listed records and are marked with their sources. A section whose records do not exist "
                        + "is marked \"Evidence not available\" with the reason.");
    }

    private static Section section(String key, String title, boolean prose, String... datasets) {
        return new Section(key, title, List.of(datasets), prose, false, null);
    }

    private static Section appendix(String key, String title, String... datasets) {
        return new Section(key, title, List.of(datasets), false, true, null);
    }

    public String abbreviation() {
        return abbreviation;
    }

    public String title() {
        return title;
    }

    /** Capabilities allowed to generate this type (FR-DGN-001). */
    public Set<Capability> capabilities() {
        return capabilities;
    }

    /** The dataset exported as CSV, or null when the type defines no CSV. */
    public @Nullable String primaryDataset() {
        return primaryDataset;
    }

    public List<Section> sections() {
        return sections;
    }

    public @Nullable Section section(String key) {
        return sections.stream().filter(s -> s.key().equals(key)).findFirst().orElse(null);
    }

    /** All datasets the type reads, in section order, then the primary table if no section shows it. */
    public Set<String> datasets() {
        Set<String> out = new LinkedHashSet<>();
        sections.forEach(s -> out.addAll(s.datasets()));
        if (primaryDataset != null) {
            out.add(primaryDataset);
        }
        return out;
    }

    /**
     * Formats the type defines (FR-DGN-002): DOCX, PDF, Markdown, HTML, text and XLSX always; CSV when
     * it has a primary table; PPTX for the summary types; the diagram formats when it has diagrams.
     */
    public List<DocumentFormat> formats(boolean hasDiagrams) {
        List<DocumentFormat> out = new ArrayList<>(List.of(DocumentFormat.DOCX, DocumentFormat.PDF, DocumentFormat.MARKDOWN,
                DocumentFormat.HTML, DocumentFormat.TEXT, DocumentFormat.XLSX));
        if (primaryDataset != null) {
            out.add(DocumentFormat.CSV);
        }
        if (slides) {
            out.add(DocumentFormat.PPTX);
        }
        if (hasDiagrams) {
            out.addAll(List.of(DocumentFormat.PNG, DocumentFormat.SVG, DocumentFormat.DRAWIO));
        }
        return out;
    }

    /** The default document number of the type in a project, for example {@code SHOP-SRS-001}. */
    public String documentNumber(String projectKey) {
        return projectKey + "-" + abbreviation + "-001";
    }
}
