package com.aisep.defects.api;

import java.util.List;
import java.util.UUID;

/** Open defects for the delivery summary and release evaluation (FR-ORC-015). */
public interface DefectQuery {

    record OpenDefect(String key, String title, String severity, String status) {}

    List<OpenDefect> openDefects(UUID projectId);
}
