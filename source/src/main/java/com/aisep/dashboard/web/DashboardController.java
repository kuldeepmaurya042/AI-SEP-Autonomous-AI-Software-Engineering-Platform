package com.aisep.dashboard.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.dashboard.application.DashboardService;
import com.aisep.identity.api.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The dashboards (SDD 13.2): administrator indicators and the signed-in user's panels. */
@RestController
class DashboardController {

    private final DashboardService dashboards;

    DashboardController(DashboardService dashboards) {
        this.dashboards = dashboards;
    }

    @GetMapping("/api/v1/dashboard/admin")
    @RequiresAccess(Operation.DASHBOARD_ADMIN_READ)
    DashboardService.AdminDashboard admin() {
        return dashboards.admin();
    }

    @GetMapping("/api/v1/dashboard/me")
    @RequiresAccess(Operation.DASHBOARD_READ)
    DashboardService.UserDashboard me() {
        return dashboards.user(CurrentUser.require().userId());
    }
}
