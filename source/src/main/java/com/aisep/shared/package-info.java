/**
 * Shared kernel: identifiers, error types, pagination and correlation context. Contains no
 * business logic. Every module may use it.
 */
@ApplicationModule(displayName = "Shared kernel", type = ApplicationModule.Type.OPEN)
@NullMarked
package com.aisep.shared;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
