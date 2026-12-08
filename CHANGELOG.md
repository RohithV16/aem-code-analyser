# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses semantic versioning.

## [Unreleased]

### ⚠ Migration — baselines written before 1.1.0

- **A Gradle plugin: `io.github.rohithv16.aem-analyser`.** `aemAnalyserCheck` is a `@CacheableTask`
  wired into `check` when the project has one. It drives the core API in-process and declares the
  project tree as an input and SARIF/text as outputs, so an unchanged tree is `UP-TO-DATE` and a
  clean build replays `FROM-CACHE` — subproject `build/` directories excluded, so a multi-module
  build caches too. It reads the committed `.aem-analyser.yml` (disabled rules, allowlists and the
  `gate:` block) and analyses a project without a `pom.xml` from its `settings.gradle(.kts)` module
  graph, applies the committed `.aem-analyser-baseline.json` (or `aemAnalyser { baseline = ... }`),
  and takes the same `failOn`/`enableSonar`/`maxWarnings` knobs as the Maven plugin, because a project
  that moves between the two must not discover a different gate. The release workflow publishes the
  plugin marker and artifact to GitHub Packages. `scripts/run-gradle-plugin-check.sh` proves the
  published coordinate, all four cache/gate states, and the failing exit code.

- **`.aem-analyser-baseline.json` files must be regenerated.** Baseline fingerprints now hash the
  rule id, subtype, normalised path and the finding's verbatim message instead of a
  digit-stripped location. The old scheme collided, so a *new* finding could be silently suppressed
  by an unrelated accepted entry. Old files are rejected rather than mis-matched: the analyser exits
  2 with `Unsupported baseline schema version 1 …`. Regenerate with:

  ```bash
  aem-analyser <project> --baseline .aem-analyser-baseline.json --update-baseline
  ```

  Then review the diff: findings that were previously accepted may reappear, which is the point —
  they were never actually matched to the waiver that hid them.

- Also one-off: SARIF bytes reorder (canonical key order, no semantic change), `partialFingerprints`
  and GitLab Code Climate fingerprints change, so GitHub/GitLab may re-file existing alerts once.
  AEM-QUAL-003 findings now arrive at Sonar as `VULNERABILITY` instead of being dropped.

### Added

- **`--diagnose RULE:PATH:LINE`** writes one `aem-analyser-diagnose-<rule>.zip` — prefilled issue
  body, finding JSON, ±5-line excerpt and environment — with the project's group id/package prefix
  and allowlist values redacted. Nothing is transmitted, and the archive is byte-identical across
  runs (and under a dead proxy). `.github/ISSUE_TEMPLATE/rule-finding.yml` makes the pasted bundle
  the required field.

- **`--import-report other.sarif --import-map aem-ids.yml`** reads another analyser's SARIF and
  accepts our findings where an explicitly mapped foreign rule overlaps the same line. Accepted
  findings leave the gate and carry SARIF
  `suppressions:[{kind:"external",status:"accepted",justification:"sonar java:S3649 @ ..."}]`.
  Unmapped foreign results are a coverage count and suppress nothing.

- **Every rule now has a clean twin.** `validation/probes-clean` mirrors the positive probes with
  each defect fixed; `validation/probes/evidence.json` names the exact positive file/line/subtype
  and its twin, and `scripts/run-rule-probes.sh` prints `PAIR OK` per rule. The evidence is
  published as `rule-evidence.json` in the jar and at `/evidence/`, and exposed by
  `--list-rules --format json`.

- **Rule-id compatibility contract.** `RuleId` carries `status`/`since`/`replacedBy`; a retired id
  in configuration, inline suppression or baseline still resolves (enablement and acceptance apply
  to the replacement) and warns once. `--list-rules --format json` and SARIF (`deprecatedIds`)
  expose the lifecycle, and a committed `rule-ids.lock` makes removal a reviewed two-release event.
  See `/compatibility/`.
- **`--mcp`** serves the Model Context Protocol over stdio (line-delimited JSON-RPC 2.0) with four
  read-only tools: `analyse` returns the compact finding list with remediation and fingerprint,
  `list_rules` the catalogue (optionally by tag), `explain_rule` one rule's full metadata, and
  `explain_finding` the finding plus its rule. The server reads the same registry, analysis engine
  and configuration layer as the gate; stdout carries protocol frames only and all logging goes to
  stderr, so an editor agent (Claude Code, Cursor, Copilot) gets the same 36 findings the build does.

- **`-f JSON`** writes `aem-analyser-report.json`, the neutral machine-readable report: a
  `schemaVersion`, the tool version, per-severity counts, each finding with its stable
  `fingerprint` and full rule metadata. Consumers that are not GitHub/GitLab/Azure/Sonar no longer
  have to scrape console text or a SARIF document. Byte-identical across runs over the same tree.

- **`-f TEXT`** writes `aem-analyser.txt` (and echoes it to stdout), one
  `file:line:col: E AEM-RULE message` line per finding — the shape vim's `:cfile`/`:make`, Emacs
  `compilation-mode`, VS Code's `$gcc` problem matcher and `grep` already parse.

- **`-f JUNIT`** writes `aem-analyser-junit.xml` so Jenkins, GitLab and Azure DevOps render findings
  on the test tab: one `<testcase>` per finding, `<failure>` for ERROR/WARNING, `<skipped/>` for
  INFO.

- **The gate can live in `.aem-analyser.yml`.** A new optional `gate:` block carries `failOn`,
  `failOnWarning`, `maxWarnings`, `minCoverage`, `maxDuplication`, `formats` and `output`, so
  `aem-analyser .` with no flags fails exactly the way the pipeline does. Precedence is per key — a
  command-line flag, then the file, then the default — and the block never changes a rule's
  severity, so it cannot reshape the findings it grades. Unknown values (e.g. `failOn: SOMETIMES`)
  exit 2 naming the offending key.

- **`--generate-completion bash|zsh|fish`** prints a completion script on stdout and exits. bash
  comes from picocli, zsh and fish are generated from the same command model, so every declared
  option is completable, `--fail-on` completes `NONE ERROR WARNING INFO` and `--format` completes
  the ten format names. An unknown shell exits 2 with a message instead of a stack trace.

- **SARIF `fixes`.** Findings the auto-fixer can repair (`java:S1128`, `java:S1125`, `java:S4719`)
  now carry `fixes[].artifactChanges[].replacements[]` — the file, `deletedRegion` and
  `insertedContent` of the exact edit `--fix` writes — so GitHub code scanning and Azure DevOps can
  render the diff and offer to apply it. Each edit is emitted once across the whole report, so
  applying every suggestion reproduces `--fix`'s output byte for byte; rules with no deterministic
  transform still carry no `fixes` entry.

- **First Maven Central release (1.0.10).** `io.github.rohithv16:aem-code-analyser`,
  `aem-analyser-core` and `aem-analyser-maven-plugin` are published with sources, javadoc and GPG
  signatures, so the plugin needs no repository entry and no token. Verified by resolving both the
  plugin goal and the library from an empty local repository. The shaded CLI stays a release asset.

- `-Prelease-central` actually works now: signed jars, sources and javadoc for the core library and
  the Maven plugin, published through the Sonatype Portal. Javadoc never built under the old profile
  (doclint rejects record components without `@param`), and the shaded CLI jar is excluded from the
  Central bundle because it bundles its own dependencies.

### Changed

- **AEM-CLOUD-009 and AEM-CLOUD-010 are published as ERROR.** Their fatal subtypes (a container
  that ships its own `jcr_root`, a bundle embedded outside an `.../install` path, a custom
  `TransportHandler` with no transport to plug into) already failed the gate at ERROR while the
  catalogue, `--explain`, the SARIF rule metadata and the reference page all said WARNING. The
  inert subtypes keep their WARNING — `UNREACHABLE_MODULE`, `LEGACY_REPLICATION_CONTENT`,
  `REPLICATION_OSGI_CONFIG` — now as a declared narrowing in `RuleId` instead of a literal in the
  evaluator, and `--explain`/`--list-rules --format json` list it (`subtypeSeverities`). The gate
  outcome for a project is unchanged; a reader of the catalogue, and a consumer that maps
  `defaultConfiguration`, now sees the level the run has always enforced.

- **`--fail-on NONE` skips the severity gate, not the quality thresholds.** Report-only mode has
  always failed the run on a `--min-coverage`, `--max-duplication` or `--max-warnings` breach; the
  reference and getting-started pages now say so instead of "always exits 0", and a test pins the
  `--fail-on NONE --max-warnings` combination.

- Maven Central publishing is a separate manual workflow (`publish-central.yml`, tag + optional dry
  run) instead of part of the release: Central has a publishing quota and a permanent public record,
  so a release only tags, publishes to GitHub Packages and attaches assets.

- README and the published site now lead with the easiest route — run it from a clone with nothing to
  install, then download the jar, then the Maven plugin — and the per-rule detail lives only in the
  generated rule catalogue (`docs/rules/`), which the site links to instead of repeating 30 rows on
  the landing page.

### Fixed

- **`AEM-CLOUD-003` no longer reads every file in the project.** System-user discovery opened
  each inventoried file as text and ran the repoinit regexes over every line, so on a 4.88 GB
  reactor it read all 4.88 GB — including six generated JSON reports of ~500 MB each — and spent
  48 s of a 51 s run doing it. The scan now honours `--max-file-size` exactly like the parsers:
  the 19 files above the 10 MiB default account for 97% of the bytes and are skipped. On the
  886-Java-file tree the rule phase fell from 46.2 s to 4.9 s and the warm run from 50.9 s to
  9.3 s, with the findings unchanged (290 errors).

- **A heap exhaustion is reported as a capacity error, not a failed gate.** `OutOfMemoryError` is
  an `Error`, so it bypassed every handler, the JVM printed a bare stack trace and the process
  exited 1 — the code CI reads as "the gate failed". It now prints one sentence naming `-Xmx` and
  exits 3 (internal error). Measured on the same tree: the run fits in `-Xmx512m` (~540 MB peak
  RSS), and at `-Xmx128m` it now fails with that message instead of a stack trace.

- **`AEM-DEAD-005` matches clientlib categories on boundaries, not substrings.** Every `.html`,
  `.jsp`, `.js` and `.xml` file was a haystack and `content.contains(category)` decided a reference,
  so a `class="site-header"` — or any longer category loaded from a template — kept the orphaned
  category `site` alive. Short, generic categories (`site`, `main`, `base`, `global`) are the common
  AEM naming, which made the rule silent on exactly the clientlibs most likely to be left behind.
  A reference now means a real load: the `categories` argument of a `data-sly-call` /
  `cq:includeClientLib` call in a `.html`/`.jsp` template, the page-policy `clientlibs` /
  `clientlibsJsHead` list, or a `dependencies`/`embed` entry of another client library. Each value is
  split into list entries and compared whole, so `site-header` never marks `site` used, and `.js`
  files and component XML are no longer read as free text.

- **`AEM-DUP-001` compares registration tuples by intersection, not by string equality.** Sling
  treats `sling.servlet.selectors`, `extensions` and `methods` as sets of alternatives, so a servlet
  registered for `{a,b}` and one registered for `{b}` both serve `resourceType.b.html` and the
  resolver picks one by bundle start order. The rule joined each list into one key and compared keys
  for equality, so the wider servlet never met the narrower one and the collision went unreported;
  deleting the byte-identical twin left the fixture silent with two servlets still claiming the same
  endpoint. Pairs are now matched per dimension with set intersection (an omitted selector/extension
  list is Sling's registration without that URL segment, so it does not overlap a named selector), a
  `service.ranking` difference still resolves the pair, and the message names the shared
  selector/extension/method instead of claiming the whole mapping is identical.

- **`AEM-DUP-001` models Sling's default for an omitted `sling.servlet.methods`.** The rule gave an
  absent property its own empty entry, which intersected nothing, so a servlet declaring
  `methods=GET` and one omitting the property at the same `service.ranking` were reported as two
  distinct endpoints and `GATE PASSED` was printed for the exact half-declared pair the rule exists
  for. Sling defaults an omitted `sling.servlet.methods` to **GET and HEAD** — the reference
  documentation says so explicitly ("regardless of which methods are actually implemented/handled by
  the servlet") and `ServletResourceProviderFactory.DEFAULT_SERVLET_METHODS` is the same set — so the
  omission now intersects `{GET, HEAD}` and collides with a declared `GET` or `HEAD`. A declared `*`
  is modelled as the one all-methods value, and extending `SlingAllMethodsServlet` changes nothing:
  the registration's methods, not the class, decide. `sling.servlet.selectors`/`extensions` keep
  their own default (the registration without that segment), because widening those to wildcards
  would report the common `resourceTypes`-plus-`extensions` servlet against every selector-specific
  one.

- **`AEM-DUP-001` pairs path conflicts inside a `service.ranking` group, not with the bucket's first
  servlet.** The rule noticed that *some* ranking in a path bucket was shared and then compared every
  servlet after the first with `list.get(0)`, so a ranked override (`service.ranking=10`) beside a
  servlet at the default `0` was reported as a duplicate of the ranking-10 servlet, with a message
  asserting an "identical service.ranking (0)" that did not exist. Sling resolves a path by ranking,
  so the pair cannot shadow anything and the finding was a false positive on the standard
  override-an-out-of-the-box-servlet pattern — while burying the real equal-ranking pair among
  equal-looking lines. Entries are now grouped by ranking and only groups with more than one member
  report, which is the shape the resourceType half of the rule already used; the peer, its related
  location and the key share the reported servlet's ranking.

- **`--changed-only` is a report scope, not a parse scope.** Narrowing the parse to the changed
  files made the run answer questions about those files from a partial graph: a changed HTL template
  that references a model in an unchanged Java file was reported as referencing a class that does
  not exist (`AEM-DEAD-004`, an error, so the gate failed on a correct change), and a component whose
  `configurationPid` is folded from an unchanged constants class no longer bound its configuration.
  The whole tree is now parsed (the content-hash cache keeps that cheap) and the scope is applied to
  the report, so a scoped run agrees with a full run about every file it reports. Findings in
  unchanged files are still withheld, but the run now says how many — on stderr for the CLI and as a
  warning from the Maven plugin — instead of looking clean.

- **A file-level finding no longer disappears from `--changed-only` runs.** An orphaned OSGi
  configuration carries no line of its own (its region is the whole-file sentinel), and the scope
  filter compared that region's line 1 against the changed lines, so editing the file anywhere below
  line 1 dropped the finding. A whole-file finding now matches whenever its file changed.

- **The parse cache sweeps temp files an interrupted write left behind.** A killed run could leave
  `<key>.json.tmp` in the cache directory forever, and two analyser processes sharing one workspace
  (a CI matrix, an IDE run beside `mvn verify`) could interleave into the same temp name and move a
  half-written entry into place. Temp names are now unique per writer (pid + sequence) and a full
  run's prune sweeps abandoned ones (older than a minute, so a live writer's file is left alone).
- **JUnit test cases keep one identity per finding.** A JUnit consumer keys a test by
  (testsuite, classname, name); GitLab stores cases in a hash keyed by
  `"#{suite_name}_#{classname}_#{name}"`. Two findings of one rule on the same line — the two
  duplicate-vhost findings in `validation/probes`, two bad embeds on one `pom.xml` line — emitted the
  same `classname`/`name`, so the second replaced the first and the test tab showed 82 tests for a
  suite that declared 84. The second and later occurrence of a `(rule, file, line)` triple is now
  named `file:line #2`, `#3`…, which keeps the documented `file:line` name for the common case and
  makes the declared count reachable.

- **The dashboard's tab fallback is JavaScript again.** `activateTab()` tested an unknown tab id
  with `if (!'tab-violations'.equals(id))` — a Java call in the inline script. A browser throws
  `TypeError: "tab-violations".equals is not a function`, so `restoreFromHash()` aborted and the
  filters, sort and the "N of M findings shown" counter were never applied for any `#tab=` value that
  is not one of the six ids (a stale link, a typo, a hand-edited URL). It now compares with `!==`, and
  a test lints the inline script for Java-only method calls.

- **The Sonar report declares its rules.** SonarQube 10.8 and later read a generic issue report as a
  `{rules, issues}` document: `ExternalIssueReportValidator` rejects an issue whose `ruleId` is not in
  `rules` ("rule with 'X' not present") and throws `Deprecated 'severity' field found` when an issue
  repeats `engineId`, `severity` or `type`. The exporter emitted the old issues-only shape, so every
  scan imported it through the deprecated path and logged "External issues were imported with a
  deprecated format which will be removed soon", with no rule name or description for any finding. It
  now emits one `rules[]` entry per rule that raised an issue (id, name, description, engineId, type,
  severity) and leaves those fields off the issues. Sonar keeps severity on the rule, so a rule whose
  findings escalate (AEM-CLOUD-009/010 are ERROR on some findings and WARNING on others) declares the
  worst level seen in the run rather than hiding the escalation.

- **AEM-PERF-004 reads the query as written, not as spelled.** The query text may now live in a
  `static final` constant, a local `String` or a `+` concatenation of those (a request parameter still
  records nothing, so no query is invented), and boundedness is a `LIMIT <n>` / `maxResults` clause
  rather than the substring `limit` — `LIKE '%limit%'` and `[acme:RateLimit]` no longer exempt a query.
  `Query.setLimit(n)` binds to the query object it is called on: a same-named `Query` in a sibling
  branch, a limit applied on one path only, or the previous object behind a reassignment no longer
  marks a different query bounded. A params map built by a helper method records no verdict instead of
  "unbounded", which is what the rule already documented.

- **AEM-PERF-003 tests for a path restriction, not for the word `where`.** `FROM [nt:base]` (and
  `element(*, nt:base)`) is now reported unless the query carries `ISDESCENDANTNODE`, `ISCHILDNODE` or
  a `/jcr:root` anchor — so the rule card's own before/after pair behaves as documented and an
  unindexed predicate such as `LOWER([jcr:title]) LIKE …` no longer reads as a traversal guard. A
  path-anchored XPath query that merely mentioned `nt:base` is no longer a false positive.

- **AEM-PERF-001/002 require a close that every path reaches.** A close after an early `return`, after a
  call chained on a call result (`rr.getResource(p).getName()`), inside a branch, or before a second
  acquisition into the same variable is no longer accepted: the close must be an unconditional
  statement of the acquisition's block or sit in the `finally` of a `try` covering it. A close that
  follows an ordinary call that can throw a checked exception (`rr.commit(); rr.close();`) is still
  accepted — proving that leaks needs exception-flow analysis the visitor does not have.

- **A same-file cleanup helper counts as a close.** `finally { closeQuietly(resolver); }` and
  `IOUtils.closeQuietly(resolver)` now release the resolver (and the session adapted from it) when the
  helper is declared in the same compilation unit and closes the parameter it is handed. A helper in
  another file or module, or one that does not close the argument, stays a finding.

- **AEM-PERF-002 recognises a resolver owned through `finally`.** `Session session =
  resolver.adaptTo(Session.class)` is clean when the factory-acquired resolver is closed in a `finally`
  (directly or through the helper), not only when it is a try-with-resources resource — including the
  `ResourceResolver resolver = null; … resolver = factory…;` shape. The suggested remedy no longer
  tells the caller to log out a session the resolver still owns.

- **AEM-PERF-001/002 accept a component field released in `@Deactivate`.** A resolver or session a
  component acquires into a field — in `@Activate`, in a method `@Activate` calls, or in a setup
  method such as `open()` that nothing in the class calls — and closes or logs out in `@Deactivate` is
  the correct DS lifecycle, and the release is now matched across the two methods. The finding still
  fires when the field is closed only inside a helper (it can run from a request thread), when a local
  of the same name shadows the field, when the field is populated from a request path, when
  `@Deactivate` forgets the close, and when a `return` before the close can skip it. `AEM-QUAL-004`
  keeps reporting the field storage, which is the finding that actually describes it.
- **A scalar rule entry in `.aem-analyser.yml` is described as one.** `AEM-SEC-001: ERROR` and a
  misspelt property under a rule used to print `unexpected setting 'AEM-SEC-001' … Allowed top-level
  keys are …`, pointing at the top of a file where nothing was wrong. The message now names the rule
  and the accepted two-line form, or the unknown property and the rule that owns it; the hint no
  longer recommends the single-line form the loader cannot parse.

- **`--list-rules`/`--explain` explain an unreadable config the way an analysis run does.** They
  used to print Jackson's class names, reference chain and `[Source: …]` fragment; both now use the
  same one-sentence diagnostic as the analysis path.

- **`-o out/aem.sarif` writes the SARIF report.** The extension of an `-o` file path now selects the
  format (`sarif`, `json`, `xml`, `txt`/`log`, `html`/`htm`) and adds it to the run, as `--help`
  promised; previously the path only relocated the HTML dashboard and `--no-html` wrote nothing.

- **`--no-cache` and `--no-sonar` complete in every shell.** picocli's bash generator omits the
  negated spelling of a `negatable` option, and zsh/fish were rendered from the same name list, so
  all three scripts now include the negated names; a test asserts every name the parser accepts
  appears in each script.

- **`--list-rules`/`--explain` reject a bad `--format`.** An unknown name previously printed the
  text table with exit 0, so `--format jsn` broke a CI step that expected JSON; it now exits 2 with
  the canonical message, and a report-only format is rejected with the two shapes the meta commands
  print.

- **`--diagnose`, `--explain` and `--severity` accept SonarJava ids.** `java:S106:path:line` was
  split at the first colon and looked up as rule `JAVA`; the selector now splits at the last two
  colons, and one shared `RuleRegistry.lookup` resolves first-party and `java:S*` ids for the CLI and
  MCP alike.

- **`--timeout` is a budget for the whole analysis.** It only guarded the Java parse loop, so a run
  could take 60× the budget, print `GATE PASSED` and exit 0. One deadline is fixed before the first
  file is read and checked between phases and before every rule evaluator; expiry stops the run as
  incomplete — exit 2 with a message naming the phase, never a gate verdict. A phase already running
  is allowed to finish.

- **`FILE_TOO_LARGE` reports the limit the user set.** A sub-MiB `--max-file-size` was divided by
  1048576 and printed as `exceeds 0 MiB`; the diagnostic now says `exceeds 100 bytes` (and
  `10485760 bytes (10 MiB)` for larger limits).
- **AEM-SEC-002 is a VULNERABILITY, not a code smell.** The rule already carried `security` tags,
  CWE-601/CWE-918 and SARIF `security-severity: 8.0`, but its `RuleType` fell through to
  `CODE_SMELL`, so `--explain` and the Sonar generic-issue import filed an open redirect / SSRF as
  a maintainability smell (MAJOR) while GitHub code scanning saw a critical security alert.
  SonarQube counts only VULNERABILITY issues toward the Security Rating, so a team gating in Sonar
  never moved when the rule fired. A rule with a SARIF security severity is now required to be
  typed VULNERABILITY by `RuleSeverityConsistencyTest`.

- **`--list-rules` no longer applies a retired id's severity to its replacement.** A project whose
  `.aem-analyser.yml` still named AEM-QUAL-006 with a severity saw AEM-QUAL-004 listed as
  `WARNING*` while `--explain` and the gate kept ERROR, because the catalogue resolved severity
  through the alias the run deliberately does not. The severity column and the JSON `severity` now
  read the exact id (enablement still resolves across the alias, as documented), and the JSON field
  is always one of `ERROR`/`WARNING`/`INFO` with a separate `overridden` flag instead of a
  `WARNING*` display marker.
- **Every entry point reaches the same verdict on the same committed config.** `aem-analyser:check`
  now reads the `gate:` block (so `failOn: NONE`, `maxWarnings`, `minCoverage`, `maxDuplication`,
  `formats` and `output` apply in Maven as they already did in the CLI and the Gradle task — an
  explicit `-Daem-analyser.*` still wins); `aemAnalyserCheck` applies `.aem-analyser-baseline.json`;
  and the `mvn site` report applies the rule overrides and the baseline, so a muted rule no longer
  appears on the published page. `scripts/run-entry-point-agreement.sh` proves the agreement, and the
  controls where the config or baseline is removed, across the CLI, `mvn check` and
  `gradle aemAnalyserCheck`.

- **`install.sh` accepts a JDK 21 that prints a `Picked up JAVA_TOOL_OPTIONS` banner.** The version
  was read from the first line of `java -version`, so a CI image or DevContainer exporting
  `JAVA_TOOL_OPTIONS`/`_JAVA_OPTIONS` failed with `[: : integer expression expected` and a message
  blaming the JDK. It now parses the line carrying `version "` and reports an undeterminable runtime
  properly.

- **`install.sh --from` works on the published release layout.** The version is inferred from the
  manifest's versioned core/plugin lines when the CLI asset is the stable `aem-analyser-cli.jar`
  (v1.0.10), and a directory holding only that jar installs even when the manifest also lists
  `aem-analyser-cli-<version>.jar` (1.0.11+). Both were documented as working and failed closed.

- **The verify page and release notes check the jar they downloaded.** `sha256sum -c SHA256SUMS.txt`
  reports the core and plugin jars as missing and exits 1 for a reader who fetched only the CLI; the
  snippets now filter the manifest to the CLI line (`… | sha256sum -c -`).

- **A stale or malformed `--baseline` is a usage error (exit 2), not an internal crash (exit 3).**
  A baseline written before the fingerprint fix (`schemaVersion: 1`), unreadable JSON or an unknown
  field is user input the run can reject: the message names the baseline file and what is wrong with
  it, and no longer claims "Could not write a report" or advises checking the output directory.

- **CLI error lines go to stderr, never into a redirected report.** An unknown `--explain` id, an
  unwritable `--history` directory and a phase crash used `println` on stdout, so
  `aem-analyser … -f JSON > report.json` received `[ERROR]` text; stdout now carries only the report.

- **`--explain` describes what a retired id does today.** AEM-QUAL-006 is shown as an alias for
  AEM-QUAL-004 instead of claiming that a config or baseline entry naming it has no effect: both
  still resolve to the replacement, matching `docs/compatibility/`.

- **AEM-QUAL-004 no longer fails the gate on project types named `Node`, `Session`, `PageManager`,
  `ResourceResolver`, `QueryBuilder`, `AssetManager` or `TagManager`.** Field types are already
  fully-qualified by the parser, so the rule now matches the exact product FQNs, excludes every type
  the project declares itself, and only falls back to a bare simple name when the type could not be
  resolved. Product-library types are still caught via their package prefix.

- **AEM-QUAL-004 no longer flags a `@Reference` service held in a field.** An injected reference is a
  container-managed, shared service instance, not per-request state — `@Reference private QueryBuilder
  queryBuilder;` is Adobe's documented Query Builder usage and no longer fails the gate. The exemption
  needs both facts: the field must be a declared DS reference *and* its type must be one the platform
  registers as a service. The eight unsafe types AEM resolves from a session instead
  (`ResourceResolver`, `Session`, `Node`, `PageManager`, `AssetManager`, `TagManager`, the servlet
  request/response) stay flagged even when annotated, because DS cannot supply them.

- **AEM-PERF-004 decides boundedness from the call site, not the query text.** A JCR 2.0 query bounded
  with `Query.setLimit(n)` — on the query variable or chained onto `createQuery(...)` — is no longer
  reported as unbounded, and a Query Builder query (`createQuery(PredicateGroup.create(params),
  session)`) is now inspected for `p.limit`, including `PredicateGroup.PARAM_LIMIT` and a value folded
  from a project constant. A params map built where the file cannot see it (a helper method, a method
  argument) records no verdict rather than a guess, so the rule does not start flagging queries it
  cannot inspect; a bare literal query with no limit still fires.

- The CLI exits with the command's own code, so an unknown flag is a usage error (2) instead of a
  silent 0 that reads as a passed gate; an internal crash is 2 as well, not a gate failure.

- Console colour is only emitted when stdout is a terminal, and `NO_COLOR` / `TERM=dumb` are honoured,
  so redirected reports no longer carry ANSI escapes into CI logs and PR comments.

- `-o out/aem.sarif` writes that file instead of creating a directory that holds the report under its
  default name; a path without a report extension keeps working as a directory.

- `--list-rules` and `--explain` mark retired rule ids as retired and name their replacement, and a
  configuration or baseline that still references a retired id now warns instead of resolving
  silently.

- One gate verdict drives both the console verdict line and the exit code, computed from
  `--fail-on`, `--fail-on-warning` and the quality thresholds: `--fail-on NONE` renders
  `GATE NOT ENFORCED` instead of `GATE FAILED`, and a `--min-coverage` / `--max-duplication` /
  `--max-warnings` breach names itself in the verdict.

- `aem-analyser.failOn=NONE` is report-only in the Maven plugin, as it already was in the CLI: the
  severity gates are skipped and only `minCoverage`, `maxDuplication` and `maxWarnings` can still
  fail the build. Any other unsupported value is now rejected with the accepted set instead of being
  silently ignored. The failure message names the rule ids that actually fired instead of always
  blaming `AEM-DEAD`.
- **AEM-CLOUD-004 sees fully-qualified usage.** The rule filtered source lines with
  `startsWith("import ")`, so `com.day.cq.wcm.api.WCMMode.EDIT` written inline without an import was
  invisible and such a project passed the gate while still using the deprecated type. The rule now
  scans every line for a qualified reference (comments excluded, lookalike names ignored) and still
  reports an imported type once, at the import.
- **The published demo is generated by a released version.** `docs/demo/index.html` named
  `1.0.11-SNAPSHOT` while `docs/_data/version.yml` published `1.0.10`. `scripts/build-demo-report.sh`
  now refuses a jar whose version is not the published one (so a SNAPSHOT can never be stamped
  into the demo), strips the local checkout path, and gained `--check`, which CI runs on every push;
  the release job regenerates the demo from the jar it just built and commits it.

- **Distinct findings in one file no longer collapse into one GitLab issue or one code-scanning
  alert.** `Fingerprint.of()` stays line-free, because that is the baseline multiset identity, but
  the JSON, SARIF and GitLab reports now publish `Fingerprint.exportedIdentities()`: the first
  occurrence keeps the bare baseline value and the following ones get `base:2`, `base:3`… in report
  order. Two `java:S1186` findings on different methods in one class now carry two fingerprints, and
  the same finding carries the same value in all three formats.

- **`--report-epoch` makes the console report reproducible too.** The default CONSOLE report ended
  with a `Phases: … ms` line, so three runs over one tree with `SOURCE_DATE_EPOCH` set produced
  three hashes while the JSON and SARIF files were byte-identical. A fixed report clock now omits
  the per-phase timings from the report; `-v` still prints them on stderr, where the numbers belong.

- **`--baseline-report` keeps an accepted finding's identity.** The INFO copy it adds to the
  gate-visible list used to rewrite `subtype` to `SUPPRESSED_BY_BASELINE` and prefix the message
  with `[baseline] `; both are hashed by `Fingerprint.of()`, so the JSON document published a
  fingerprint that matched neither the baseline entry nor SARIF's `partialFingerprints` for the same
  finding. The copy now keeps the real subtype and message, the JSON/SARIF/baseline values agree, and
  the `[baseline]` marker is rendered by the console and text reports from the acceptance origin.

- **The JSON document no longer publishes an empty text range.** A whole-line finding carried
  `TextRegion(line, 1, line, 1)`; SARIF widened it to `1..2` and Sonar to `0..1` on their own, while
  JSON copied the zero-width value and told a dashboard to highlight nothing. `TextRegion` now
  normalises a same-line span to at least one character, so every format describes the same text.

- **`-o out/aem.json` with two JSON formats is a usage error, not a silently lost report.** JSON,
  SONAR and GITLAB all write `.json`, and the CLI matched the `-o` extension instead of the format,
  so `-f JSON,SONAR -o out/aem.json` let the Sonar exporter replace the JSON report (20 bytes,
  exit 0). Each `ReportFormat` now carries its canonical file name: a canonically named `-o` file goes
  to that format and the others go to the parent directory, a sole format matching the extension
  still gets the file, and a genuinely ambiguous path exits 2 naming the two formats and their
  canonical names.

## [1.0.10] — 2026-11-16

### Added

- **First Maven Central release (1.0.10).** `io.github.rohithv16:aem-code-analyser`,
  `aem-analyser-core` and `aem-analyser-maven-plugin` are published with sources, javadoc and GPG
  signatures, so the plugin needs no repository entry and no token. Verified by resolving both the
  plugin goal and the library from an empty local repository. The shaded CLI stays a release asset.

- `-Prelease-central` actually works now: signed jars, sources and javadoc for the core library and
  the Maven plugin, published through the Sonatype Portal. Javadoc never built under the old profile
  (doclint rejects record components without `@param`), and the shaded CLI jar is excluded from the
  Central bundle because it bundles its own dependencies.

## [1.0.9] — 2026-11-16

### Changed

- The user-facing docs were rewritten around what the tool does now — run it from a clone, then the
  installed jar, then the Maven plugin — and the per-rule detail moved to the generated rule
  catalogue, which the site now presents through its own index page.

### Build

- Maven Central publishing was prepared behind the `release-central` profile: sources, javadoc and
  GPG signatures per artefact, the shaded CLI excluded from the Central bundle, and the Central
  account, namespace and token steps documented. The first Central release followed in 1.0.10.

## [1.0.8] — 2026-11-16

### Changed

- **The project root is optional.** With no arguments the analyser uses the current directory and,
  when run inside a module, the reactor that owns it. Discovery walks past module POMs (a POM whose
  declared parent exists on disk is a module) and stops at an empty `<relativePath/>`, because that
  parent is resolved from a repository. Previously it stopped at the first POM, so running inside
  `bundle/` analysed that module alone and silently lost every cross-module finding.
- A positional project root is accepted: `aem-analyser .`.

### Added

- `scripts/run-from-source.sh` — run the analyser straight from a clone, rebuilding only when
  sources changed.
- Releases now attach the core and plugin jars **and their POMs**, so the plugin can be installed
  offline with `install:install-file` and needs no registry token.

### Fixed

- Documentation claimed the Maven plugin could be consumed from JitPack. It cannot: JitPack relocates
  the groupId and Maven rejects a plugin whose descriptor declares a different group. JitPack is
  documented for `aem-analyser-core` only.
- Removed the CI step that rewrote documented versions; it silently did nothing on the previous two
  releases. Snippets now use `${aem-analyser.version}` with a link to the releases page.

## [1.0.7] — 2026-11-16

### Added

- Release assets include `aem-analyser-core` and `aem-analyser-maven-plugin` (previously only the
  shaded CLI jar), with `SHA256SUMS.txt` covering every attached file.
- Release notes lead with the token-free consumption route; the GitHub Packages route states its
  `read:packages` requirement.

## [1.0.6] — 2026-11-16

### Fixed

- The release workflow's documented-version sync anchored on the development POM version instead of
  the newest tag, so it changed nothing (superseded in 1.0.8 by removing the rewrite entirely).

## [1.0.5] — 2026-11-16

### Fixed

- SARIF marks retired rule ids with `defaultConfiguration.enabled: false`, so consumers and the probe
  checker can distinguish a retired rule (`AEM-QUAL-006`) from one produced by another engine
  (`AEM-DUP-010`, PMD CPD). Without the distinction the new validation job demanded a probe for a
  rule that can never fire.

## [1.0.4] — 2026-11-16

### Changed

- Every rule delegates violation-path rendering to `RuleContext.relativePath(Path)`, replacing 27
  near-identical private helpers — the copies had drifted, and five never normalised Windows
  separators.
- Rule registration moved to `RuleCatalog`, which is validated against `RuleId` at startup: an
  unknown id, a duplicate producer, or an id with no producer now fails immediately instead of
  silently changing what a report contains.
- Retired `AemQual006Rule`; `AEM-QUAL-004` owns the check. The id remains for baselines.

### Added

- `validation/reactor` — a three-module project with pinned expected findings, covering injection
  through a wildcard import, a `@Reference` on a shared base class, an OSGi PID built from a constant
  in another class, a factory PID amendment and a cross-module clientlib reference.
- `scripts/run-reactor-validation.sh` and `scripts/check-rule-docs.sh`; both run in the new CI
  `validation` job alongside the rule probes, which had never run in CI before.
- Rule pages are now generated end to end (the retired/other-engine notes moved into the generator),
  so a stale page fails CI instead of shipping.

### Removed

- `plans/` (42 files) and `docs/AEM_CODE_ANALYSER_SPECIFICATION.md` — implemented work recorded in
  this changelog, and a 1374-line document that restated `PROJECT.md` and `docs/rules/`.

### Build

- Release versioning moved into `scripts/next-version.py`: a `-SNAPSHOT` publishes that version
  instead of incrementing again, main is left on the next `-SNAPSHOT`, and an existing tag fails
  unless `force=true`.

### Added

- HTML dashboard upgrades: sortable finding columns, group-by rule/file, deep links and per-finding
  permalinks, client-side CSV/JSON export, PR-ready Markdown summaries, a Run Health tab for parser
  diagnostics and baseline-accepted findings, persistent dark mode, a print stylesheet, keyboard
  navigation and a no-JavaScript fallback.
- Rule-probe validation harness: `validation/probes` (one deliberate positive case for all 30
  rules), `scripts/run-rule-probes.sh`, `scripts/inject-rule-probes.sh` and
  `scripts/check_rule_probes.py`. The checker fails when a rule is missing, is only demonstrated by
  non-probe code, is absent from `expected-rules.txt`, or has no probe at all.
- Structured analysis diagnostics (`AnalysisDiagnostic`, `DiagnosticSink`) surfaced on the console,
  via CLI `--verbose`, Maven `<verbose>` and SARIF `toolExecutionNotifications`.
- Baseline support: `--baseline`, `--update-baseline`, Maven `<baseline>`/`<updateBaseline>`, with a
  stable fingerprint that ignores line moves.
- Inline suppression directives: `aem-analyser-disable-next-line`, `aem-analyser-disable-file`.
- CLI `--ignore-config` and `--dependency-jars`; Maven `<ignoredConfigPaths>` and `<dependencyJars>`.
- Maven `formats`/`outputFile` on both goals, a shared `AbstractAnalyserMojo`, and a `<format>` alias.
- `LICENSE` (Apache-2.0), `<licenses>` metadata, `CONTRIBUTING.md`, `SECURITY.md`, `CHANGELOG.md`.

### Fixed

- `AEM-DUP-002` primary and related locations are now deterministic: duplicate groups are ordered
  by path instead of filesystem discovery order.
- SARIF related locations are no longer double-wrapped in `physicalLocation`, and the whole document
  is byte-identical across runs (stable rule catalogue order and stable `ruleIndex` values).
- JavaParser upgraded to 3.28.2, so Java 21 constructs such as `var` inside record patterns are
  parsed instead of producing a `JAVA_PARSE_ERROR` and silently skipping the file.
- `ignoredConfigPaths` is now actually applied (reactor-relative globs).
- Runmode index stores each runmode individually.
- Hyphenated OSGi PIDs are accepted; ambiguous legacy factory splits are disambiguated against
  component PIDs.
- `AEM-DEAD-002A` unions all bound OCDs, is case-sensitive and no longer normalises config keys.
- Deleted the dead second producer of `AEM-DUP-010`.
- `--fix` re-analyses before writing reports and computing the exit code.
- Platform PID prefixes no longer match across package-segment boundaries.
- `.content.xml` PIDs no longer carry a bogus `.content` suffix.
- Reactor root is no longer scanned as a content module; duplicate findings are collapsed.
- Resource lifecycle false positives (`AEM-PERF-001/002`) for borrowed resolvers and sessions owned
  by a try-with-resources resolver.
- `AEM-CLOUD-003` now detects `getServiceResourceResolver(null)` with no bundle-level mapping.
- AEM-aware Sonar suppressions for Metatype reserved names, servlet lifecycle no-ops and JCR node
  literals.
- `@Component(service = {})` no longer inherits implemented interfaces; explicit service lists win.
- `AEM-DEAD-003C` skips factory, disabled, programmatically activated and `REQUIRE` components.
- Method-level and constructor-parameter `@Reference` injections are captured.
- Git changed-file resolution handles renames, untracked directories, spaces/unicode and
  merge-base `--since` diffs.
- SARIF uses the real build version, correct `informationUri`, `helpUri` and valid regions.

## [1.0.0] - 2026-11-15

Initial public snapshot of the Phase 1 cross-boundary dead-code analyser.

### Fixed (after 1.0.0 snapshot)

- `AEM-CLOUD-003` no longer reports an ERROR when `getServiceResourceResolver` receives an unresolved
  Java constant instead of a literal subservice; `Constants.FIELD` constants declared in the same
  file now resolve to their value.
- Removed example-project-specific wording from production code.

### Fixed (genericity / false positives)

- `AEM-CLOUD-003` no longer treats an unevaluable map variable as an explicit `null` subservice, and
  fails open when mapper configuration exists but cannot be matched per bundle.
- `AEM-PERF-002` treats sessions adapted from borrowed resolvers (parameters, injected fields,
  request/asset resolvers) as borrowed views, not leaks.
- `AEM-DEAD-003B` recognises Sling Models consumed through `@Self`/`@ChildResource` injection,
  superclasses, interfaces and return types, and ignores nested injection DTOs.
- `AEM-DEAD-004` indexes `.java` files inside content packages (`jcr_root`).
- `AEM-DUP-010` rejects same-file overlapping windows, delegation-only blocks, and reports both
  file paths.
- `AEM-CLOUD-001` downgrades `config.local` findings to WARNING; `AEM-SEC-001` downgrades
  `data-sly-element` unsafe contexts to WARNING.
- Generalised report wording: no invented secret names, no internal Sonar check class names, no
  "BUILD FAILURE" for a gate scan, `Target:` instead of `Target PID:`.

- Service-resolver analysis is API-shape independent: factory `getResourceResolver(Map)`,
  `getServiceResourceResolver`, repository `loginService`/`login`, generic auth-map construction
  (`Map.ofEntries`, `entry`, `put`, wrappers) and receiver-type ownership.
- Administrative-access detection covers generic `login`/resolver calls using `admin`/`anonymous`
  credentials, not only two deprecated method names.
- `AEM-QUAL-003` detects OCD-style scheduler properties and `Scheduler`/`ScheduleOptions` fields.

### Added

- HTML duplication tab now lists individual duplicate block pairs with kind, both
  `path:start-end` locations, line/token counts, and a source preview.

### Added (enhancement wave)

- Rule documentation generator (`--generate-rule-docs`) and 30 generated pages under `docs/rules/`.
- Enforcer/reproducible build, `quality`, `run-its`, `release-central` and `api-check` profiles.
- SARIF/Sonar schema-conformance tests, CI OS matrix and Maven Invoker IT.
- CLI `execute()` seam, `--max-file-size`, `--timeout`, `--config`, `--baseline-report`,
  `--history`, `--history-limit`.
- `.aem-analyser.yml` project configuration, per-bundle service-user mappings, changed-file
  prefilter, runmode precedence resolver.
- Sling Models `@Via`/`@Exporter` and multiline HTL `data-sly-use`.
- Duplicate-block fingerprints and comment-aware code-line counts.
- New rules: `AEM-DEAD-005`, `AEM-SEC-002`, `AEM-PERF-004`, `AEM-QUAL-006`, `AEM-CLOUD-004/005`.
- Run-history trend table in the HTML report.

### Changed

- HTML dashboard is generated on every CLI/Maven run by default; disable with `--no-html` or
  `<generateHtml>false</generateHtml>`.
- Maven gained parity flags for changed-only/since, fixes, quality gates, history and baseline
  reporting; parameter aliases `maxFileSize` and `timeout` added.
- GitHub Pages site under `docs/` (theme, landing page, 30 rule pages) with a Pages deployment
  workflow.

### Added

- Deliberate rule-probe reactor (`validation/probes`) covering all 29 rules, plus
  `scripts/run-rule-probes.sh` and `scripts/inject-rule-probes.sh` for safe validation against a
  temporary copy of any AEM repository.
- Fixed Sling Models `resourceType` parsing from `@Model(resourceType=...)` and fully-qualified
  interface/superclass resolution (surfaced by the probes).
