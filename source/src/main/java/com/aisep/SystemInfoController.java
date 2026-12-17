package com.aisep;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public product name and version, used by the login page and the About dialog. It lives in the
 * application root because it belongs to no business module.
 */
@RestController
@RequestMapping("/api/v1/system")
class SystemInfoController {

    record SystemInfo(String product, String version) {}

    private final String version;

    SystemInfoController(ObjectProvider<BuildProperties> buildProperties) {
        BuildProperties build = buildProperties.getIfAvailable();
        this.version = build != null && build.getVersion() != null ? build.getVersion() : "development";
    }

    @GetMapping("/info")
    @RequiresAccess(Operation.SYSTEM_INFO_READ)
    SystemInfo info() {
        return new SystemInfo("AI-SEP", version);
    }
}
