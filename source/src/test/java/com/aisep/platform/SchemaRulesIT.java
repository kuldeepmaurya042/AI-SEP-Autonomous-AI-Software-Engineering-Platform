package com.aisep.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.aisep.testsupport.EmbeddedPostgresSupport;
import com.aisep.testsupport.TestProperties;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Rules for the database schema after all migrations (DATA-01, DATA-03, DATA-04, DATA-07, FR-AUD-002):
 * checked against the real PostgreSQL catalogue, so a migration that breaks one fails the build.
 */
@SpringBootTest(useMainMethod = UseMainMethod.ALWAYS)
class SchemaRulesIT {

    private static final String DATABASE = EmbeddedPostgresSupport.createDatabase("schemarules");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, DATABASE);
    }

    @Autowired JdbcClient jdbc;

    private Set<String> tables() {
        return new TreeSet<>(jdbc.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE'")
                .query(String.class).list());
    }

    @Test
    @Tag("DATA-01")
    void theEntitiesOfTheDataDesignExist() {
        Set<String> tables = tables();
        // SDD 12.2 table catalogue, by the names used in the migrations.
        assertThat(tables).containsAll(List.of(EXPECTED));
    }

    @Test
    @Tag("DATA-03")
    void everyTableHasAPrimaryKeyAndEveryForeignKeyIsIndexed() {
        List<String> noPk = jdbc.sql("""
                SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                 WHERE n.nspname = 'public' AND c.relkind = 'r'
                   AND NOT EXISTS (SELECT 1 FROM pg_constraint k WHERE k.conrelid = c.oid AND k.contype = 'p')
                """).query(String.class).list();
        assertThat(noPk).as("tables without a primary key").isEmpty();
        List<String> unindexed = jdbc.sql("""
                SELECT c.conrelid::regclass || '(' || array_to_string(ARRAY(SELECT a.attname FROM unnest(c.conkey) k
                       JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k), ',') || ')'
                  FROM pg_constraint c JOIN pg_namespace n ON n.oid = c.connamespace
                 WHERE c.contype = 'f' AND n.nspname = 'public'
                   -- users are never deleted (trigger users_no_delete), so references to them need no index for cascades
                   AND c.confrelid <> 'users'::regclass
                   AND NOT EXISTS (SELECT 1 FROM pg_index i WHERE i.indrelid = c.conrelid
                                     AND (i.indkey::int2[])[0:array_length(c.conkey, 1) - 1] @> c.conkey
                                     AND (i.indkey::int2[])[0:array_length(c.conkey, 1) - 1] <@ c.conkey)
                """).query(String.class).list();
        assertThat(unindexed).as("foreign keys without an index starting with their columns").isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM pg_trigger WHERE tgname = 'users_no_delete'").query(Long.class).single())
                .as("the exemption for users relies on this trigger").isEqualTo(1);
    }

    @Test
    @Tag("DATA-03")
    void referencedEntitiesHaveUuidKeys() {
        List<String> notUuid = jdbc.sql("""
                SELECT DISTINCT c.confrelid::regclass || '.' || a.attname || ' ' || format_type(a.atttypid, a.atttypmod)
                  FROM pg_constraint c JOIN pg_namespace n ON n.oid = c.connamespace
                  JOIN pg_attribute a ON a.attrelid = c.confrelid AND a.attnum = ANY(c.confkey)
                 WHERE c.contype = 'f' AND n.nspname = 'public' AND format_type(a.atttypid, a.atttypmod) <> 'uuid'
                """).query(String.class).list();
        assertThat(notUuid).as("referenced keys that are not UUIDs").isSubsetOf(ALLOWED_NON_UUID_REFERENCES);
    }

    @Test
    @Tag("DATA-07")
    void timestampsAreStoredWithTimeZone() {
        List<String> naive = jdbc.sql("""
                SELECT table_name || '.' || column_name FROM information_schema.columns
                 WHERE table_schema = 'public' AND data_type IN ('timestamp without time zone', 'time without time zone')
                """).query(String.class).list();
        assertThat(naive).as("timestamp columns without time zone").isSubsetOf(ALLOWED_NAIVE);
    }

    @Test
    @Tag("DATA-04")
    void userEditableAggregatesCarryAVersion() {
        Map<String, String> versioned = Map.ofEntries(VERSIONED);
        for (Map.Entry<String, String> e : versioned.entrySet()) {
            assertThat(jdbc.sql("""
                    SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' AND table_name = :t AND column_name = :c
                    """).param("t", e.getKey()).param("c", e.getValue()).query(Long.class).single())
                    .as(e.getKey() + "." + e.getValue()).isEqualTo(1);
        }
    }

    @Test
    @Tag("DATA-10")
    void evidenceIsWrittenOnceByTheApplicationRole() {
        List<String> writeOnce = List.of("run_evidence", "test_executions", "test_assets", "test_case_versions", "test_plans",
                "requirement_versions", "baseline_items", "clarification_answers", "extracted_fragments", "release_artifacts",
                "deployment_verifications", "delivery_summaries", "architecture_artifact_versions", "architecture_decisions",
                "architecture_diagrams", "implementation_plans", "issue_transitions", "scm_operations", "scm_pull_requests",
                "document_section_prose", "agent_messages", "agent_definition_versions", "ai_usage_records", "model_prices",
                "optin_disclosures");
        for (String table : writeOnce) {
            assertThat(jdbc.sql("SELECT has_table_privilege(current_user, :t, 'UPDATE')").param("t", table).query(Boolean.class)
                    .single()).as(table + " is written once").isFalse();
            assertThat(jdbc.sql("SELECT has_table_privilege(current_user, :t, 'INSERT')").param("t", table).query(Boolean.class)
                    .single()).as(table + " takes new records").isTrue();
        }
        assertThat(jdbc.sql("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_name = 'test_executions' AND column_name = 'corrects'""").query(Long.class).single())
                .as("corrections are linked records").isEqualTo(1);
    }

    @Test
    @Tag("FR-AUD-002") @Tag("DATA-09")
    void theApplicationRoleCannotRewriteTheAuditTrail() {
        for (String table : List.of("audit_log", "audit_chain_anchor")) {
            for (String privilege : List.of("UPDATE", "DELETE", "TRUNCATE")) {
                assertThat(jdbc.sql("SELECT has_table_privilege(current_user, :t, :p)").param("t", table).param("p", privilege)
                        .query(Boolean.class).single()).as(table + " " + privilege).isFalse();
            }
        }
        assertThat(jdbc.sql("SELECT has_table_privilege(current_user, 'audit_log', 'INSERT')").query(Boolean.class).single()).isTrue();
    }

    static final String[] EXPECTED = {
        "agent_definition_versions", "agent_definitions", "agent_messages", "agent_sessions", "agent_tool_calls",
        "ai_budget_alerts", "ai_budget_reservations", "ai_budgets", "ai_models", "ai_usage_records",
        "approval_policies", "approvals", "architecture_artifact_versions", "architecture_artifacts",
        "architecture_change_requests", "architecture_decisions", "architecture_diagrams", "audit_chain_anchor",
        "audit_log", "baseline_items", "bootstrap_state", "capabilities", "change_requests", "clarification_answers",
        "clarification_questions", "clarification_rounds", "defect_links", "defect_owner_requests", "defects",
        "delivery_summaries", "deployment_verifications", "destructive_authorizations", "document_section_prose",
        "document_templates", "document_versions", "documents", "execution_state", "extracted_fragments",
        "finding_owner_requests", "generated_document_files", "generated_document_versions", "generated_documents",
        "implementation_plans", "issue_transitions", "job_attempts", "job_events", "job_steps", "jobs", "model_prices",
        "notification_preferences", "notifications", "optin_disclosures", "orchestration_plans", "ownership_transfers",
        "password_reset_tokens", "platform_settings", "preflight_reports", "project_members", "project_optins",
        "project_settings", "project_stage_status", "project_tasks", "projects", "register_entries",
        "release_artifacts", "release_criteria", "release_deviations", "releases", "requirement_baselines",
        "requirement_key_counters", "requirement_versions", "requirements", "run_evidence", "sandbox_images",
        "sandbox_runs", "scm_operations", "scm_pull_requests", "scm_repositories", "security_findings",
        "security_scans", "security_scopes", "stage_statuses", "task_dependencies", "test_assets", "test_case_versions",
        "test_cases", "test_executions", "test_plans", "test_runs", "test_suites", "threat_models", "trace_links",
        "user_capabilities", "user_mfa", "users"
    };
    /**
     * Natural keys of fixed catalogues and of external identifiers (D-220): capability, checkpoint and agent
     * role enumerations, provider model identifiers, disclosure version numbers, and Spring Session's own key.
     */
    static final List<String> ALLOWED_NON_UUID_REFERENCES = List.of("agent_definitions.role text", "ai_models.model_id text",
            "approval_policies.checkpoint text", "capabilities.id smallint", "optin_disclosures.version integer",
            "spring_session.primary_id character(36)");
    /** Flyway's own history table. */
    static final List<String> ALLOWED_NAIVE = List.of("flyway_schema_history.installed_on");
    /** DATA-04: projects, requirements, test cases, defects, documents and settings, plus other edited aggregates. */
    @SuppressWarnings("unchecked")
    static final Map.Entry<String, String>[] VERSIONED = new Map.Entry[] {
        Map.entry("projects", "version"), Map.entry("project_settings", "version"), Map.entry("requirements", "current_version"),
        Map.entry("test_cases", "current_version"), Map.entry("defects", "version"), Map.entry("generated_documents", "current_version"),
        Map.entry("documents", "current_version"), Map.entry("platform_settings", "version"), Map.entry("users", "version"),
        Map.entry("security_findings", "version"), Map.entry("scm_repositories", "version"), Map.entry("notification_preferences", "version")
    };
}
