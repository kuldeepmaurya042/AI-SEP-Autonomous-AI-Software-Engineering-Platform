package com.aisep;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point of the AI-SEP modular monolith.
 *
 * <p>The JAR contains no {@code application.yml}. Built-in defaults come from {@link
 * ApplicationDefaults}; every installation supplies exactly one external configuration file via
 * {@code --spring.config.location} (SDD ADR-16).
 */
// Sign-in goes only through AuthenticationService; Boot's default in-memory user must not exist.
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
@EnableScheduling
public class AisepApplication {

    public static void main(String[] args) {
        createApplication().run(args);
    }

    /** Creates the application with the built-in defaults applied; also used by tests. */
    public static SpringApplication createApplication() {
        SpringApplication application = new SpringApplication(AisepApplication.class);
        application.setDefaultProperties(ApplicationDefaults.values());
        return application;
    }
}
