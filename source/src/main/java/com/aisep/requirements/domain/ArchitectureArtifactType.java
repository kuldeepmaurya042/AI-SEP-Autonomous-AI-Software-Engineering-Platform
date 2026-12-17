package com.aisep.requirements.domain;

/**
 * The 14 design artifacts the Architect delivers (FR-AGT-002). The master specification's §13
 * list is not in the project folder; this set is the working list until the sponsor confirms it
 * (OPEN-M11-01).
 */
public enum ArchitectureArtifactType {
    SYSTEM_CONTEXT("System context"),
    ARCHITECTURE_OVERVIEW("Architecture overview (containers)"),
    COMPONENT_DESIGN("Component design"),
    MODULE_STRUCTURE("Module and package structure"),
    DATA_MODEL("Data model"),
    DATABASE_DESIGN("Database design"),
    API_DESIGN("API design"),
    SEQUENCE_FLOWS("Key interaction sequences"),
    DEPLOYMENT_ARCHITECTURE("Deployment architecture"),
    SECURITY_ARCHITECTURE("Security architecture"),
    INTEGRATION_DESIGN("Integration design"),
    NON_FUNCTIONAL_DESIGN("Performance, scalability and availability design"),
    TECHNOLOGY_STACK("Technology stack and rationale"),
    OPERATIONS_DESIGN("Error handling, logging and monitoring design");

    private final String label;

    ArchitectureArtifactType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
