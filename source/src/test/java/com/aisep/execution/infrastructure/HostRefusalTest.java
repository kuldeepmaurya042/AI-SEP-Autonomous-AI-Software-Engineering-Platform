package com.aisep.execution.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.dockerjava.api.exception.BadRequestException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** ERR-09: an execution host's own refusal reaches the run detail in words an administrator can act on. */
@Tag("ERR-09")
class HostRefusalTest {

    @Test
    void dockersReasonIsPassedOnWithAHintForMissingCgroups() {
        String detail = DockerExecutionEnvironment.hostRefusal(new BadRequestException(
                "Status 400: {\"message\":\"NanoCPUs can not be set, as your kernel does not support CPU CFS scheduler or the cgroup is not mounted\"}\n"));
        assertThat(detail).startsWith("Execution host refused the sandbox: NanoCPUs can not be set")
                .contains("must enforce CPU and memory limits");
    }

    @Test
    void otherFailuresKeepOnlyTheirType() {
        assertThat(DockerExecutionEnvironment.hostRefusal(new java.io.IOException("socket /secret/path"))).isEqualTo("Execution host error: IOException");
    }
}
