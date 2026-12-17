package com.aisep.notification.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.identity.api.CurrentUser;
import com.aisep.notification.application.EventHub;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Server-Sent Events (SDD 13.1): per user and per project, with {@code Last-Event-ID} replay. */
@RestController
class EventStreamController {

    private final EventHub hub;

    EventStreamController(EventHub hub) {
        this.hub = hub;
    }

    private static long lastId(@Nullable String header) {
        try {
            return header == null ? 0 : Math.max(0, Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @GetMapping(value = "/api/v1/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RequiresAccess(Operation.EVENTS_STREAM)
    SseEmitter mine(@RequestHeader(name = "Last-Event-ID", required = false) @Nullable String lastEventId) {
        return hub.subscribe(CurrentUser.require().userId(), null, lastId(lastEventId));
    }

    @GetMapping(value = "/api/v1/projects/{id}/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RequiresAccess(value = Operation.PROJECT_EVENTS_STREAM, projectIdParam = "id")
    SseEmitter project(@PathVariable UUID id,
            @RequestHeader(name = "Last-Event-ID", required = false) @Nullable String lastEventId) {
        return hub.subscribe(CurrentUser.require().userId(), id, lastId(lastEventId));
    }
}
