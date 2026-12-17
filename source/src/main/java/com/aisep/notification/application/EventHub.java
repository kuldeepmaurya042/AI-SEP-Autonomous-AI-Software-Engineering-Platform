package com.aisep.notification.application;

import com.aisep.access.api.AccessDecision;
import com.aisep.access.api.AccessDecisions;
import com.aisep.access.api.AccessRequest;
import com.aisep.access.api.Operation;
import com.aisep.jobs.api.JobEvent;
import com.aisep.jobs.api.JobScheduler;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Fans job events and notifications out to open SSE streams. Each stream has its own queue drained by a virtual
 * thread, so a slow browser never blocks a job. Streams re-check their access every 30 seconds and
 * are closed when it is gone (a removed member or deactivated user stops receiving events).
 */
@Component
public class EventHub {

    private static final Logger log = LoggerFactory.getLogger(EventHub.class);
    private static final int REPLAY_LIMIT = 1000;
    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(30);

    private final JobScheduler jobs;
    private final AccessDecisions decisions;
    private final JsonMapper json;
    private final Set<Subscriber> subscribers = ConcurrentHashMap.newKeySet();

    EventHub(JobScheduler jobs, AccessDecisions decisions, JsonMapper json) {
        this.jobs = jobs;
        this.decisions = decisions;
        this.json = json;
    }

    private final class Subscriber {
        final UUID userId;
        final @Nullable UUID projectId;
        final SseEmitter emitter;
        final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>(10_000);
        volatile long lastSent;
        volatile boolean open = true;

        Subscriber(UUID userId, @Nullable UUID projectId, SseEmitter emitter, long lastSent) {
            this.userId = userId;
            this.projectId = projectId;
            this.emitter = emitter;
            this.lastSent = lastSent;
        }

        boolean matches(JobEvent e) {
            return projectId == null ? userId.equals(e.requestedBy()) : projectId.equals(e.projectId());
        }

        void offer(Object item) {
            if (open && !queue.offer(item)) {
                close();
            }
        }

        void drain() {
            try {
                while (open) {
                    Object item = queue.poll(1, TimeUnit.SECONDS);
                    if (item == null) {
                        continue;
                    }
                    if (item instanceof Push push) {
                        emitter.send(SseEmitter.event().name("notification").data(push.json(), MediaType.APPLICATION_JSON));
                    } else if (item instanceof JobEvent e) {
                        if (e.eventId() <= lastSent) {
                            continue;
                        }
                        emitter.send(SseEmitter.event().id(Long.toString(e.eventId())).data(payload(e),
                                MediaType.APPLICATION_JSON));
                        lastSent = e.eventId();
                    } else {
                        emitter.send(SseEmitter.event().comment("keep-alive"));
                    }
                }
            } catch (IOException | IllegalStateException e) {
                close();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                close();
            }
        }

        void close() {
            if (open) {
                open = false;
                subscribers.remove(this);
                try {
                    emitter.complete();
                } catch (RuntimeException ignored) {
                    // already closed by the container
                }
            }
        }
    }

    /** A notification for one user's own stream (event name {@code notification}, no replay id). */
    private record Push(UUID userId, String json) {}

    /** Sends a notification to the user's open personal streams (FR-DSH-004). */
    public void push(UUID userId, Map<String, Object> notification) {
        Push push = new Push(userId, json.writeValueAsString(notification));
        for (Subscriber s : subscribers) {
            if (s.projectId == null && s.userId.equals(userId)) {
                s.offer(push);
            }
        }
    }

    private String payload(JobEvent e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.eventId());
        m.put("jobId", e.jobId().toString());
        m.put("projectId", e.projectId() == null ? null : e.projectId().toString());
        m.put("type", e.eventType());
        m.put("payload", json.readTree(e.payloadJson()));
        m.put("createdAt", e.createdAt().toString());
        return json.writeValueAsString(m);
    }

    /** Opens a stream; events after {@code lastEventId} are replayed first. */
    public SseEmitter subscribe(UUID userId, @Nullable UUID projectId, long lastEventId) {
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());
        Subscriber s = new Subscriber(userId, projectId, emitter, 0);
        emitter.onCompletion(s::close);
        emitter.onTimeout(s::close);
        emitter.onError(t -> s.close());
        subscribers.add(s);
        List<JobEvent> replay = projectId == null ? jobs.eventsForUser(userId, lastEventId, REPLAY_LIMIT)
                : jobs.eventsForProject(projectId, lastEventId, REPLAY_LIMIT);
        replay.forEach(s::offer);
        s.offer("hello");
        Thread.ofVirtual().name("sse-" + userId).start(s::drain);
        return emitter;
    }

    @EventListener
    void on(JobEvent event) {
        for (Subscriber s : subscribers) {
            if (s.matches(event)) {
                s.offer(event);
            }
        }
    }

    @Scheduled(fixedDelayString = "PT15S")
    void keepAlive() {
        subscribers.forEach(s -> s.offer("ping"));
    }

    @Scheduled(fixedDelayString = "PT30S")
    void recheckAccess() {
        for (Subscriber s : subscribers) {
            AccessRequest request = s.projectId == null ? AccessRequest.of(s.userId, Operation.EVENTS_STREAM)
                    : AccessRequest.of(s.userId, Operation.PROJECT_EVENTS_STREAM, s.projectId);
            if (decisions.decide(request) instanceof AccessDecision.Deny) {
                log.info("Closing an event stream whose access was withdrawn");
                s.close();
            }
        }
    }

    int openStreams() {
        return subscribers.size();
    }
}
