package com.aisep.project.application;

import com.aisep.identity.api.UserDeactivated;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** Freezes the projects of a deactivated Owner (FR-PRJ-007, BR-14). Runs after the deactivation commits. */
@Component
class OwnerDeactivationListener {

    private final ProjectService projects;

    OwnerDeactivationListener(ProjectService projects) {
        this.projects = projects;
    }

    @ApplicationModuleListener
    void on(UserDeactivated event) {
        projects.freezeProjectsOf(event.userId());
    }
}
