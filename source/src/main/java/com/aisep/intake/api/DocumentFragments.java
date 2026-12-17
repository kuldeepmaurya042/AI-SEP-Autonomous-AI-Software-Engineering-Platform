package com.aisep.intake.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Extracted content for the requirements module and agents. Every fragment is untrusted data
 * (FR-DOC-012): callers must wrap it as data, never as instructions, before it reaches a model.
 */
public interface DocumentFragments {

    record Fragment(UUID documentId, String documentName, int version, int seq, String kind, String content,
            Map<String, Object> sourceRef, @Nullable Double ocrConfidence, boolean lowConfidence, boolean partial) {}

    /** Fragments of the current version of every document of the project, in document and sequence order. */
    List<Fragment> currentFragments(UUID projectId);
}
