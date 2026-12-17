package com.aisep.securitytesting.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Security testing limits ({@code aisep.security.*}). */
@ConfigurationProperties("aisep.security")
public record SecurityProperties(Integer activeScanMinutes, Integer maxReportMegabytes) {

    public SecurityProperties {
        activeScanMinutes = activeScanMinutes == null ? 10 : Math.max(1, Math.min(activeScanMinutes, 120));
        maxReportMegabytes = maxReportMegabytes == null ? 50 : Math.max(1, maxReportMegabytes);
    }
}
