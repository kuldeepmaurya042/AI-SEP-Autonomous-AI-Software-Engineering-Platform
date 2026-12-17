package com.aisep.access.infrastructure;

import com.aisep.access.api.Capabilities.Grant;
import com.aisep.access.api.Capability;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code capabilities} and {@code user_capabilities} (SDD 12.2). */
@Repository
public class JdbcCapabilityStore {

    private final JdbcClient jdbc;

    JdbcCapabilityStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Grant> grantsOf(UUID userId) {
        record Row(int capabilityId, UUID grantedBy, Instant grantedAt) {}
        return jdbc.sql("SELECT capability_id, granted_by, granted_at FROM user_capabilities WHERE user_id = :u ORDER BY capability_id")
                .param("u", userId)
                .query((rs, n) -> new Row(rs.getInt(1), rs.getObject(2, UUID.class), rs.getTimestamp(3).toInstant()))
                .list().stream()
                .flatMap(r -> Capability.byId(r.capabilityId()).map(c -> new Grant(c, r.grantedBy(), r.grantedAt())).stream())
                .toList();
    }

    public Set<Capability> capabilitiesOf(UUID userId) {
        EnumSet<Capability> result = EnumSet.noneOf(Capability.class);
        jdbc.sql("SELECT capability_id FROM user_capabilities WHERE user_id = :u")
                .param("u", userId)
                .query(Integer.class).list()
                .forEach(id -> Capability.byId(id).ifPresent(result::add));
        return result;
    }

    public Map<UUID, Set<Capability>> capabilitiesOf(Collection<UUID> userIds) {
        Map<UUID, Set<Capability>> result = new HashMap<>();
        userIds.forEach(id -> result.put(id, EnumSet.noneOf(Capability.class)));
        if (userIds.isEmpty()) {
            return result;
        }
        jdbc.sql("SELECT user_id, capability_id FROM user_capabilities WHERE user_id = ANY(:ids)")
                .param("ids", userIds.toArray(UUID[]::new))
                .query((rs, n) -> {
                    UUID user = rs.getObject(1, UUID.class);
                    Capability.byId(rs.getInt(2)).ifPresent(c -> result.get(user).add(c));
                    return null;
                })
                .list();
        return result;
    }

    public Set<UUID> holders(Capability capability) {
        return new HashSet<>(jdbc.sql("SELECT user_id FROM user_capabilities WHERE capability_id = :c")
                .param("c", capability.id())
                .query(UUID.class).list());
    }

    /** Inserts the grant; false if it already existed. */
    public boolean insert(UUID userId, Capability capability, UUID grantedBy, Instant at) {
        return jdbc.sql("""
                        INSERT INTO user_capabilities (user_id, capability_id, granted_by, granted_at)
                        VALUES (:u, :c, :by, :at) ON CONFLICT (user_id, capability_id) DO NOTHING
                        """)
                .param("u", userId).param("c", capability.id()).param("by", grantedBy).param("at", Timestamp.from(at))
                .update() == 1;
    }

    /** Deletes the grant; false if there was none. */
    public boolean delete(UUID userId, Capability capability) {
        return jdbc.sql("DELETE FROM user_capabilities WHERE user_id = :u AND capability_id = :c")
                .param("u", userId).param("c", capability.id())
                .update() == 1;
    }

    /** Keys registered in the database, to check the enum and the registry agree. */
    public Map<Integer, String> registry() {
        Map<Integer, String> result = new HashMap<>();
        jdbc.sql("SELECT id, key FROM capabilities").query((rs, n) -> result.put(rs.getInt(1), rs.getString(2))).list();
        return result;
    }
}
