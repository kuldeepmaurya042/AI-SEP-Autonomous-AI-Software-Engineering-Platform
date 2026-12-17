package com.aisep.platform.api;

/** Result of storing a file: its path relative to the storage root, SHA-256 (hex) and size. */
public record StoredArtifact(String relativePath, String sha256, long sizeBytes) {}
