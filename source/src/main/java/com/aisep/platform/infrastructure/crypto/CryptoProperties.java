package com.aisep.platform.infrastructure.crypto;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code aisep.crypto.*}. {@code masterKeys} is bound from the {@code AISEP_MASTER_KEYS}
 * environment variable: comma-separated {@code v<N>:<base64 32-byte key>} entries.
 */
@ConfigurationProperties("aisep.crypto")
public record CryptoProperties(@DefaultValue("") String masterKeys) {}
