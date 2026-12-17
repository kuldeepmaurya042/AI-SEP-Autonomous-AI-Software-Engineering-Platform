# [(${doc.fields.title})]

| Field | Value |
|---|---|
| Document number | [(${fmt.cell(doc.fields.documentNumber)})] |
| Version | [(${doc.fields.version})] |
| Status | [(${doc.fields.status})] |
| Owner role | [(${doc.fields.ownerRole})] |
| Date | [(${doc.fields.date})] |
| Project | [(${fmt.cell(doc.fields.projectName)})] ([(${doc.fields.projectKey})]) |
| Requirement baseline | [(${doc.fields.baseline})] |
| Commit | [(${doc.fields.commit})] |

## Revision history

| Version | Date | Status | Change |
|---|---|---|---|
[# th:each="r : ${doc.revisions}"]| [(${r.version})] | [(${r.date})] | [(${r.status})] | [(${fmt.cell(r.note)})] |
[/]
## Contents

[# th:each="s : ${doc.sections}"]- [(${s.heading})]
[/]
[# th:each="s : ${doc.sections}"]
## [(${s.heading})]
[# th:each="b : ${s.blocks}"][# th:switch="${b.kind}"][# th:case="'NORMAL'"]
[(${b.text})]
[/][# th:case="'HEADING'"]
### [(${b.text})]
[/][# th:case="'BULLET'"]- [(${b.text})]
[/][# th:case="'CODE'"]
```
[(${b.text})]
```
[/][# th:case="'TABLE'"]
*Table [(${b.number})]: [(${b.title})]*

|[# th:each="c : ${b.columns}"] [(${fmt.cell(c)})] |[/]
[(${fmt.separator(b.columns)})]
[# th:each="row : ${b.rows}"]|[# th:each="c : ${row}"] [(${fmt.cell(c)})] |[/]
[/][/][# th:case="'FIGURE'"]
![Figure [(${b.number})]: [(${b.title})]]([(${b.file})].svg)

*Figure [(${b.number})]: [(${b.title})]* ([(${b.format})] source: [(${b.file})].[(${b.format == 'MERMAID' ? 'mmd' : 'puml'})])
[/][# th:case="'UNAVAILABLE'"]
> **Evidence not available —** [(${b.reason})] ([(${b.title})])
[/][# th:case="'PROSE'"][# th:each="p : ${b.paragraphs}"][# th:if="${p.kind == 'BULLET'}"]- [(${p.text})]
[/][# th:unless="${p.kind == 'BULLET'}"]
[(${p.text})]
[/][/]
*[(${b.note})]*
[/][/][/][/]
## References

[# th:each="r : ${doc.references}"]- [[(${r.id})]] [(${r.title})] — dataset `[(${r.dataset})]`, version `[(${r.version})]`
[/]
