package com.aisep.notification.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.identity.api.CurrentUser;
import com.aisep.notification.application.NotificationService;
import com.aisep.shared.Errors;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's notification centre and e-mail settings (SDD 13.2, FR-DSH-004). */
@RestController
class NotificationController {

    private final NotificationService notifications;

    NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    record PreferencesRequest(@Nullable Boolean emailEnabled, @Nullable @Size(max = 20) List<String> types, @Nullable Long version) {}

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    @GetMapping("/api/v1/notifications")
    @RequiresAccess(Operation.NOTIFICATION_READ)
    NotificationService.Page list(@RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(required = false) @Nullable String before, @RequestParam(defaultValue = "30") int limit) {
        Instant cursor = null;
        if (before != null && !before.isBlank()) {
            try {
                cursor = Instant.parse(before);
            } catch (DateTimeParseException e) {
                throw new Errors.BadRequest("INVALID_CURSOR", "before must be an ISO-8601 instant.");
            }
        }
        return notifications.list(me(), unreadOnly, cursor, limit);
    }

    @GetMapping("/api/v1/notifications/unread-count")
    @RequiresAccess(Operation.NOTIFICATION_READ)
    Map<String, Long> unread() {
        return Map.of("unreadCount", notifications.unread(me()));
    }

    @PostMapping("/api/v1/notifications/{id}/read")
    @RequiresAccess(Operation.NOTIFICATION_UPDATE)
    Map<String, Long> read(@PathVariable UUID id) {
        return Map.of("unreadCount", notifications.markRead(me(), id));
    }

    @PostMapping("/api/v1/notifications/read-all")
    @RequiresAccess(Operation.NOTIFICATION_UPDATE)
    Map<String, Long> readAll() {
        return Map.of("unreadCount", notifications.markAllRead(me()));
    }

    @GetMapping("/api/v1/notifications/preferences")
    @RequiresAccess(Operation.NOTIFICATION_READ)
    NotificationService.Preferences preferences() {
        return notifications.preferences(me());
    }

    @PutMapping("/api/v1/notifications/preferences")
    @RequiresAccess(Operation.NOTIFICATION_UPDATE)
    NotificationService.Preferences save(@Valid @RequestBody PreferencesRequest body) {
        if (body.emailEnabled() == null) {
            throw new Errors.BadRequest("EMAIL_ENABLED_REQUIRED", "emailEnabled is required.");
        }
        List<String> types = body.types() == null ? List.of() : body.types();
        if (types.size() > 20) {
            throw new Errors.BadRequest("TOO_MANY_TYPES", "At most 20 types.");
        }
        return notifications.savePreferences(me(), body.emailEnabled(), types, body.version());
    }
}
