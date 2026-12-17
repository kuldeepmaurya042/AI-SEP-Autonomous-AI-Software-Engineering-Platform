package com.aisep.documents.application;

import java.time.Duration;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Document generation settings ({@code aisep.documents.*}): the name of the registered image (default
 * {@code render}, built as {@code aisep/render:1}) that renders PDF
 * and diagrams, how often current documents are checked for changed inputs, and the template upload
 * limit.
 */
@ConfigurationProperties("aisep.documents")
public record DocumentProperties(@Nullable String renderImage, @Nullable Duration stalenessInterval,
        @Nullable Integer maxTemplateMegabytes) {

    public DocumentProperties {
        renderImage = renderImage == null || renderImage.isBlank() ? "render" : renderImage.strip();
        stalenessInterval = stalenessInterval == null || stalenessInterval.isNegative() || stalenessInterval.isZero()
                ? Duration.ofMinutes(5) : stalenessInterval;
        maxTemplateMegabytes = maxTemplateMegabytes == null ? 10 : Math.max(1, Math.min(maxTemplateMegabytes, 100));
    }
}
