package com.aisep.access.spi;

import com.aisep.access.api.ContentScope;
import java.util.Set;
import java.util.UUID;

/** Cloud AI opt-in of a project (SRS 4.4 step 8, D-02), implemented by the governance module. */
public interface OptInPolicy {

    /** True when every scope has an approved, unrevoked opt-in for the project. */
    boolean covers(UUID projectId, Set<ContentScope> scopes);
}
