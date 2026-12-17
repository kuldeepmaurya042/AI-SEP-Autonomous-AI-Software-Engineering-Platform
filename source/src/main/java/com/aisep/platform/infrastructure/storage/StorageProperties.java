package com.aisep.platform.infrastructure.storage;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code aisep.storage.*}: location of the artifact storage directory (SDD 12.4). */
@ConfigurationProperties("aisep.storage")
public record StorageProperties(@DefaultValue("/var/lib/ai-sep/storage") Path root) {}
