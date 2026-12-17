# Licences of the document-rendering components (FR-DGN-010)

No component is licensed under the AGPL. Versions are those built and tested in M15 (2026-11-11).

## In the application (JAR)

| Component | Version | Licence | Use |
| --- | --- | --- | --- |
| Apache POI (poi, poi-ooxml, poi-ooxml-lite) | 5.5.1 | Apache-2.0 | DOCX, XLSX, PPTX rendering; DOCX templates |
| Thymeleaf | 3.1.5.RELEASE | Apache-2.0 | Markdown, HTML and text templates |
| OGNL (Thymeleaf dependency) | 3.3.4 | Apache-2.0 | Template expressions (restricted by Thymeleaf 3.1) |

## In the render sandbox image `aisep/render:1` (never on the application server)

| Component | Version | Licence | Use |
| --- | --- | --- | --- |
| PlantUML, LGPL edition (`net.sourceforge.plantuml:plantuml-lgpl`) | 1.2026.9 | LGPL-3.0-or-later | PlantUML diagrams to PNG/SVG |
| Mermaid CLI (`@mermaid-js/mermaid-cli`) and Mermaid | 12.2.0 | MIT | Mermaid diagrams to PNG/SVG |
| Puppeteer (Mermaid CLI dependency) | as resolved by npm | Apache-2.0 | Drives the headless browser |
| elkjs (Mermaid dependency) | 0.12.1 | EPL-2.0 OR GPL-3.0-or-later (used under EPL-2.0) | Graph layout |
| Font Awesome Free (Mermaid dependency) | 7.3.1 | CC-BY-4.0 (icons), OFL-1.1 (fonts), MIT (code) | Diagram icons |
| Other Mermaid CLI dependencies | — | MIT, ISC, Apache-2.0, BSD-3-Clause, 0BSD, Unlicense, OFL-1.1, (MPL-2.0 OR Apache-2.0) | — |
| LibreOffice Writer (Ubuntu `libreoffice-writer-nogui`) | 24.2.7 | MPL-2.0 | DOCX to PDF |
| Graphviz (Ubuntu) | 2.42.2 | EPL-1.0 | PlantUML layouts |
| OpenJDK runtime (Ubuntu `default-jre-headless`) | 21 | GPL-2.0 with Classpath Exception | Runs PlantUML |
| Chromium (from `aisep/playwright:1`) | as in that image | BSD-3-Clause and others | Runs Mermaid |
| DejaVu fonts / Liberation fonts (Ubuntu) | 2.37 / 2.1.5 | Bitstream Vera licence / OFL-1.1 | Fonts in PDF and images |

The licence list of the Mermaid CLI dependency tree was read from the installed `package.json` files of
`deployment/images/render/mmdc` (162 packages); the PlantUML licence from its Maven Central POM.
