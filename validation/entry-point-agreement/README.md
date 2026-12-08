# Entry-point agreement fixture

Issues [#110](https://github.com/RohithV16/aem-code-analyser/issues/110),
[#111](https://github.com/RohithV16/aem-code-analyser/issues/111) and
[#112](https://github.com/RohithV16/aem-code-analyser/issues/112): every entry point must reach the
same verdict on the same committed configuration.

The tree deliberately holds two ERROR findings:

| Rule | File | Handling |
| --- | --- | --- |
| `AEM-DUP-001` | `AlphaServlet`/`BetaServlet` (same `sling.servlet.paths`) | muted by `.aem-analyser.yml` |
| `AEM-QUAL-008` | `UnprovidedReferenceProbe` (mandatory `@Reference`, no registration) | accepted in the baseline |

`scripts/run-entry-point-agreement.sh` proves the contract in two passes over one fixture:

1. **gate** — the committed `gate: failOn: NONE` is what lets a run with an error-severity finding
   left pass. CLI, `mvn check` and `gradle aemAnalyserCheck` all exit 0.
2. **baseline** — with the gate removed from the config, only the muted rule plus the accepted
   baseline keep the tree green. All three exit 0 again; without the baseline the Gradle task fails.

The control removes `.aem-analyser.yml` and the baseline: every entry point then exits 1, and
`mvn site` no longer lists the muted rule (pass 1) after the fix.

Run it (needs the reactor built and a Gradle 8.10 installation):

```bash
mvn -DskipTests install -pl aem-analyser-maven-plugin,aem-analyser-cli -am
scripts/run-entry-point-agreement.sh aem-analyser-cli/target/aem-analyser-cli.jar
```
