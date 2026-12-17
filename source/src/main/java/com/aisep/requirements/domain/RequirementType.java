package com.aisep.requirements.domain;

/** Requirement types (FR-REQ-001) and the prefix of their keys. */
public enum RequirementType {
    FUNCTIONAL("FR"),
    NON_FUNCTIONAL("NFR"),
    CONSTRAINT("CON"),
    INTERFACE("IF"),
    DATA("DATA");

    private final String prefix;

    RequirementType(String prefix) {
        this.prefix = prefix;
    }

    public String prefix() {
        return prefix;
    }

    public String key(int number) {
        return prefix + "-" + String.format("%03d", number);
    }
}
