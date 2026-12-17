/**
 * Document intake: uploads and typed requirement text, content-signature checks, malware scanning,
 * immutable versions with hashes, parsing and OCR in the parsing sandbox, and the extracted
 * fragments with source references that agents later read as untrusted data (SRS FR-DOC-001..013;
 * SDD 10.1; ADR-10).
 */
@ApplicationModule(displayName = "Intake")
@NullMarked
package com.aisep.intake;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
