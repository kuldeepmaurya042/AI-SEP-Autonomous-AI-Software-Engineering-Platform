package com.aisep.agent.application;

import com.aisep.ai.api.AgentRole;
import com.aisep.jobs.spi.JobContext;
import com.aisep.jobs.spi.JobHandler;
import com.aisep.jobs.spi.JobOutcome;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * One job type per agent role, each declaring the role's operation, so the job engine checks the
 * requester's right to run that agent before the job starts and on every change of rights (BR-04..06).
 */
@Configuration(proxyBeanMethods = false)
class AgentJobHandlers {

    record Handler(AgentRole role, AgentRunner runner) implements JobHandler {
        @Override
        public String type() {
            return AgentRoles.jobType(role);
        }

        @Override
        public String operation() {
            return AgentRoles.runOperation(role).name();
        }

        @Override
        public JobOutcome handle(JobContext context) {
            return runner.run(context, role);
        }
    }

    @Bean
    JobHandler orchestratorSession(AgentRunner runner) {
        return new Handler(AgentRole.ORCHESTRATOR, runner);
    }

    @Bean
    JobHandler analystSession(AgentRunner runner) {
        return new Handler(AgentRole.REQUIREMENTS_ANALYST, runner);
    }

    @Bean
    JobHandler architectSession(AgentRunner runner) {
        return new Handler(AgentRole.ARCHITECT, runner);
    }

    @Bean
    JobHandler developerSession(AgentRunner runner) {
        return new Handler(AgentRole.DEVELOPER, runner);
    }

    @Bean
    JobHandler testerSession(AgentRunner runner) {
        return new Handler(AgentRole.TESTER, runner);
    }

    @Bean
    JobHandler securityTesterSession(AgentRunner runner) {
        return new Handler(AgentRole.SECURITY_TESTER, runner);
    }

    @Bean
    JobHandler documentationSession(AgentRunner runner) {
        return new Handler(AgentRole.DOCUMENTATION, runner);
    }
}
