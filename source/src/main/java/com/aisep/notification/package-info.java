/**
 * Live events to the browser over Server-Sent Events (FR-DSH-003, FR-AI-008): a stream per user and
 * per project with replay from {@code job_events} through {@code Last-Event-ID}. In-app and e-mail
 * notifications (FR-DSH-004, M17) are derived from audit records in the same transaction and pushed
 * to the user's stream.
 */
@ApplicationModule(displayName = "Notification")
@NullMarked
package com.aisep.notification;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
