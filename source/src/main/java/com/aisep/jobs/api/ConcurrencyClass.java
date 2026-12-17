package com.aisep.jobs.api;

/** Groups of jobs that share a concurrency limit (SDD 7.1); the limits are runtime settings (section {@code limits}). */
public enum ConcurrencyClass {
    AGENT_SESSION,
    BUILD,
    TEST,
    SCAN,
    PARSE,
    RENDER,
    GIT,
    SYSTEM
}
