package com.aisep.requirements.application;

import com.aisep.requirements.api.BaselineQuery;
import com.aisep.requirements.infrastructure.JdbcRequirementStore;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class BaselineQueryService implements BaselineQuery {

    private final JdbcRequirementStore store;
    private final BaselineService baselines;

    BaselineQueryService(JdbcRequirementStore store, BaselineService baselines) {
        this.store = store;
        this.baselines = baselines;
    }

    @Override
    public Optional<ApprovedBaseline> approved(UUID projectId) {
        return baselines.approved(projectId).map(b -> new ApprovedBaseline(b.id(), b.baselineNo(), b.contentHash(),
                store.baselineEntries(b.id()).stream().map(e -> new BaselineRequirement(e.reqKey(), e.version().type(),
                        e.version().priority(), e.version().text(), e.version().acceptanceCriteria(),
                        e.version().versionNo())).toList()));
    }
}
