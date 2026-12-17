package com.aisep.access.api;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Agent capability grants (FR-PRM-001..005). Administrators manage them; users read their own. */
public interface Capabilities {

    record Grant(Capability capability, UUID grantedBy, Instant grantedAt) {}

    /** Current grants of a user, ordered by capability. */
    List<Grant> grantsOf(UUID userId);

    /** Current capabilities of each listed user (users without grants map to an empty set). */
    Map<UUID, Set<Capability>> capabilitiesOf(Collection<UUID> userIds);

    /** Users holding the capability. */
    Set<UUID> holders(Capability capability);

    /**
     * Grants a capability; audited with old and new value. Returns false if it was already held
     * (nothing changes and nothing is audited).
     */
    boolean grant(UUID actorId, UUID userId, Capability capability, @Nullable String reason);

    /**
     * Revokes a capability; the reason is mandatory (FR-PRM-002). Takes effect for new requests at
     * once and for running jobs at their next step (FR-PRM-003, BR-05). Returns false if it was not held.
     */
    boolean revoke(UUID actorId, UUID userId, Capability capability, String reason);
}
