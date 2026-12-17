package com.aisep.documents.application;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import com.aisep.documents.spi.DocumentSource;
import com.aisep.documents.spi.DocumentSource.Dataset;

/** The datasets offered by all modules, by name. A dataset name answered by two sources is a configuration error. */
@Component
public class DocumentSources {

    private static final Logger log = LoggerFactory.getLogger(DocumentSources.class);

    private final ObjectProvider<DocumentSource> provider;
    private volatile @Nullable Map<String, DocumentSource> byName;
    private volatile List<DocumentSource> sources = List.of();

    /** Sources are resolved on first use: they depend on modules that in turn reach the documents module. */
    DocumentSources(ObjectProvider<DocumentSource> provider) {
        this.provider = provider;
    }

    private Map<String, DocumentSource> byName() {
        Map<String, DocumentSource> map = byName;
        if (map == null) {
            synchronized (this) {
                map = byName;
                if (map == null) {
                    List<DocumentSource> all = provider.orderedStream().toList();
                    Map<String, DocumentSource> built = new HashMap<>();
                    for (DocumentSource s : all) {
                        for (String name : s.datasets()) {
                            DocumentSource previous = built.put(name, s);
                            if (previous != null) {
                                throw new IllegalStateException("Dataset " + name + " is offered by both "
                                        + previous.getClass().getName() + " and " + s.getClass().getName());
                            }
                        }
                    }
                    sources = all;
                    byName = built;
                    map = built;
                }
            }
        }
        return map;
    }

    public boolean offers(String name) {
        return byName().containsKey(name);
    }

    /** The dataset, or an unavailable one when no module offers it or building it failed. */
    public Dataset dataset(UUID projectId, String name) {
        DocumentSource s = byName().get(name);
        if (s == null) {
            return Dataset.unavailable(name, name, "No module supplies the records for \"" + name + "\".");
        }
        try {
            Optional<Dataset> d = s.dataset(projectId, name);
            return d.orElseGet(() -> Dataset.unavailable(name, name, "The records for \"" + name + "\" are not available."));
        } catch (RuntimeException e) {
            log.warn("Dataset {} failed for project {}: {}", name, projectId, e.toString());
            return Dataset.unavailable(name, name, "The records could not be read: " + e.getClass().getSimpleName() + ".");
        }
    }

    public String version(UUID projectId, String name) {
        DocumentSource s = byName().get(name);
        if (s == null) {
            return "none";
        }
        try {
            return s.version(projectId, name);
        } catch (RuntimeException e) {
            log.warn("Dataset version {} failed for project {}: {}", name, projectId, e.toString());
            return "error";
        }
    }

    /** Context facts from every source (baseline number, commit). */
    public Map<String, String> context(UUID projectId) {
        Map<String, String> out = new LinkedHashMap<>();
        byName();
        for (DocumentSource s : sources) {
            try {
                out.putAll(s.context(projectId));
            } catch (RuntimeException e) {
                log.warn("Document context from {} failed: {}", s.getClass().getSimpleName(), e.toString());
            }
        }
        return out;
    }
}
