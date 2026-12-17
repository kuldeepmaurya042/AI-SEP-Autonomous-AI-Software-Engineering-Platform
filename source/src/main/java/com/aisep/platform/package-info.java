/**
 * Platform services: runtime settings, artifact storage, credential encryption, secret masking,
 * web cross-cutting concerns (correlation IDs, Problem Details, SPA serving) and health.
 */
@ApplicationModule(displayName = "Platform")
@NullMarked
package com.aisep.platform;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
