/**
 * Document generation: the 24 document types, templates per format, documents assembled only from
 * the modules' records (gaps marked as "Evidence not available"), rendering to DOCX, PDF, XLSX, CSV,
 * TXT, Markdown, HTML, PPTX and diagram files, versioning with the inputs used, and staleness
 * (SRS FR-DGN-001..011, BR-33; SDD 10.2).
 */
@ApplicationModule(displayName = "Documents")
@NullMarked
package com.aisep.documents;

import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.ApplicationModule;
