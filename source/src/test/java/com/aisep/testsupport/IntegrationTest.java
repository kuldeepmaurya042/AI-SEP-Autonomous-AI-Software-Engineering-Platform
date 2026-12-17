package com.aisep.testsupport;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class for integration tests against the shared embedded PostgreSQL database. The context
 * starts through {@code main}, so built-in defaults apply exactly as in production.
 */
@SpringBootTest(useMainMethod = UseMainMethod.ALWAYS)
public abstract class IntegrationTest {

    @DynamicPropertySource
    static void sharedDatabase(DynamicPropertyRegistry registry) {
        TestProperties.register(registry, EmbeddedPostgresSupport.SHARED_DATABASE);
    }
}
