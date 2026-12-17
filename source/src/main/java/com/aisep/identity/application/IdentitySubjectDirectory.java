package com.aisep.identity.application;

import com.aisep.access.spi.SubjectDirectory;
import com.aisep.identity.api.Role;
import com.aisep.identity.api.UserStatus;
import com.aisep.identity.infrastructure.JdbcUserStore;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Answers the access module's account-state questions from the users table, fresh on every call. */
@Component
class IdentitySubjectDirectory implements SubjectDirectory {

    private final JdbcUserStore store;
    private final Clock clock;

    IdentitySubjectDirectory(JdbcUserStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    @Override
    public Optional<Subject> find(UUID userId) {
        return store.findById(userId).map(u -> new Subject(
                u.id(), u.role() == Role.ADMIN, u.status() == UserStatus.ACTIVE, u.isLocked(clock.instant())));
    }
}
