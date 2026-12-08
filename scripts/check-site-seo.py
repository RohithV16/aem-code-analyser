#!/usr/bin/env python3
"""Fails when the published site's discovery surfaces drift from the generated rule reference.

The rule pages are generated (RuleDocsGenerator writes one per rule id), and the sitemap is produced
by jekyll-sitemap from the source tree at build time, so nothing here can be checked by grepping a
committed sitemap. This script instead derives the URL set and the structured data from the same
sources Jekyll reads and asserts the invariants that make the site indexable:

* every rule in the registry has its own page under /issues/<anchor>/,
* those pages are indexable (front matter, no ``sitemap: false``) and have distinct titles,
* every JSON-LD block in the layout include is valid JSON once its Liquid values are substituted,
* the layout emits the SoftwareApplication, TechArticle and BreadcrumbList entities.

Run with no arguments from the repository root; exits non-zero on the first broken invariant.
"""

from __future__ import annotations

import json
import re
import sys
from html import unescape
from pathlib import Path

DOCS = Path(sys.argv[1] if len(sys.argv) > 1 else "docs")
SITE_ORIGIN = "https://rohithv16.github.io"
JSON_LD = re.compile(r'<script type="application/ld\+json">(.*?)</script>', re.S)
LIQUID_OUTPUT = re.compile(r"\{\{.*?\}\}", re.S)


def front_matter(path: Path) -> dict[str, str]:
    text = path.read_text(encoding="utf-8")
    if not text.startswith("---\n"):
        return {}
    end = text.find("\n---", 3)
    if end < 0:
        return {}
    data: dict[str, str] = {}
    key = None
    for line in text[4:end].split("\n"):
        if not line.strip():
            continue
        if line[:1].isspace() and key:
            data[key] = (data[key] + " " + line.strip()).strip()
            continue
        if ":" in line:
            key, value = line.split(":", 1)
            value = value.strip()
            if len(value) >= 2 and value[0] == value[-1] == '"':
                value = value[1:-1].replace('\\"', '"').replace("\\\\", "\\")
            data[key.strip()] = value
    return data


def page_url(path: Path) -> str:
    rel = path.relative_to(DOCS).as_posix()
    for index in ("index.html", "index.md"):
        if rel.endswith(index):
            rel = rel[: -len(index)]
    return "/" + rel if rel else "/"


def site_config() -> dict[str, str]:
    config: dict[str, str] = {}
    text = (DOCS / "_config.yml").read_text(encoding="utf-8")
    for line in text.split("\n"):
        match = re.match(r"^(url|baseurl|title|repository):\s*(.+)$", line)
        if match:
            config[match.group(1)] = match.group(2).strip().strip('"')
    return config


def published_pages() -> list[dict[str, str]]:
    pages = []
    for path in sorted(DOCS.rglob("*")):
        if not path.is_file() or path.suffix not in (".html", ".md"):
            continue
        if any(part.startswith("_") for part in path.relative_to(DOCS).parts[:-1]):
            continue
        if path.name == "README.md":
            continue
        data = front_matter(path)
        pages.append({"path": path, "url": page_url(path), **data})
    return pages


def check_structure(pages: list[dict[str, str]]) -> list[dict[str, str]]:
    rule_pages = [p for p in pages if re.fullmatch(r"/issues/[a-z0-9-]+/", p["url"])]
    index = [p for p in pages if p["url"] == "/issues/"]
    assert index, "the filterable index page /issues/ is missing"
    # Derived, not hard-coded: the rule set grows, and a literal count turns every new rule into a
    # site failure. The invariant that matters is one page per rule card on the index.
    cards = len(re.findall(r'class="rule-card"', Path(str(index[0]["path"])).read_text(encoding="utf-8")))
    assert cards > 0, "the /issues/ index has no rule cards"
    assert len(rule_pages) == cards, (
        f"expected one page per rule card ({cards}), found {len(rule_pages)}")

    titles: dict[str, str] = {}
    for page in rule_pages:
        anchor = page["url"].strip("/").split("/")[-1]
        assert page.get("layout") == "default", f"{page['url']} must use the default layout (canonical + JSON-LD)"
        assert page.get("rule_id"), f"{page['url']} is missing rule_id front matter"
        assert page["rule_id"].lower() == anchor, f"{page['url']} rule_id does not match its URL"
        assert page.get("description"), f"{page['url']} has no meta description"
        assert "sitemap" not in page or page["sitemap"] != "false", f"{page['url']} is excluded from the sitemap"
        title = page.get("title", "")
        assert title.startswith(page["rule_id"] + " "), f"{page['url']} title must lead with its rule id: {title}"
        assert title not in titles, f"{page['url']} and {titles[title]} share the title {title!r}"
        titles[title] = page["url"]

    index_page = index[0]
    assert index_page.get("sitemap") != "false", "/issues/ must stay indexable"
    return rule_pages


def check_structured_data() -> None:
    layout = (DOCS / "_layouts/default.html").read_text(encoding="utf-8")
    include = DOCS / "_includes/structured-data.html"
    assert include.is_file(), "docs/_includes/structured-data.html is missing"
    assert 'rel="canonical"' in layout, "the layout must emit a canonical link"
    assert "structured-data.html" in layout, "the layout must include the structured data partial"

    text = include.read_text(encoding="utf-8")
    blocks = JSON_LD.findall(text)
    assert len(blocks) == 3, f"expected SoftwareApplication, TechArticle and BreadcrumbList, found {len(blocks)}"
    # Values are interpolated with jsonify so a quote in a rule description cannot break the block;
    # the two exceptions are the pre-escaped crumb array and its numeric position counter.
    types = set()
    for block in blocks:
        for expression in LIQUID_OUTPUT.findall(block):
            if expression.strip() in ("{{ sd_crumbs }}", "{{ sd_position }}"):
                continue
            assert "jsonify" in expression, f"JSON-LD value is not escaped with jsonify: {expression.strip()}"
        parsed = json.loads(LIQUID_OUTPUT.sub('"x"', block))
        assert parsed["@context"] == "https://schema.org", "every block must declare the schema.org context"
        types.add(parsed["@type"])
    assert types == {"SoftwareApplication", "TechArticle", "BreadcrumbList"}, f"unexpected entity set: {types}"


def check_fonts() -> None:
    """No page may load a stylesheet or face from another origin: the site has to paint offline."""
    offenders = []
    for path in sorted(DOCS.rglob("*")):
        if not path.is_file() or path.suffix not in (".html", ".md", ".css", ".js"):
            continue
        if any(part.startswith("_") for part in path.relative_to(DOCS).parts[:-1]):
            continue
        text = path.read_text(encoding="utf-8", errors="ignore")
        for origin in ("fonts.googleapis.com", "fonts.gstatic.com"):
            if origin in text:
                offenders.append(f"{path.relative_to(DOCS)} -> {origin}")
    assert not offenders, "third-party font origins remain: " + ", ".join(offenders)

    css = (DOCS / "assets/css/site.css").read_text(encoding="utf-8")
    layout = (DOCS / "_layouts/default.html").read_text(encoding="utf-8")
    for family, weight, file in (
        ("Geist", "100 900", "geist-latin.woff2"),
        ("JetBrains Mono", "400 500", "jetbrains-mono-latin.woff2"),
    ):
        face = re.search(r'@font-face\s*\{[^}]*font-family:\s*"' + re.escape(family) + r'"[^}]*\}', css, re.S)
        assert face, f"site.css has no @font-face for {family}"
        assert "font-display: swap" in face.group(0), f"{family} must use font-display: swap"
        assert f"font-weight: {weight}" in face.group(0), f"{family} must declare the variable weight range {weight}"
        assert f'url("../fonts/{file}")' in face.group(0), f"{family} must load /assets/fonts/{file}"
        assert "unicode-range:" in face.group(0), f"{family} must declare its latin unicode-range"
        assert f"/assets/fonts/{file}" in layout, f"the layout must preload {file}"
        font_file = DOCS / "assets/fonts" / file
        assert font_file.is_file(), f"docs/assets/fonts/{file} is missing"
        assert font_file.read_bytes()[:4] == b"wOF2", f"docs/assets/fonts/{file} is not a woff2 file"
    assert layout.count('rel="preload"') >= 2, "both faces must be preloaded"


def check_search_index(pages: list[dict[str, str]]) -> None:
    """The ⌘K palette is only as complete as its corpus, and the corpus is a generated file."""
    index_path = DOCS / "assets/search-index.json"
    assert index_path.is_file(), "docs/assets/search-index.json is missing (run scripts/build-search-index.py)"
    try:
        entries = json.loads(index_path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as failure:
        raise AssertionError(f"search-index.json is not valid JSON: {failure}") from failure
    assert isinstance(entries, list) and entries, "search-index.json must be a non-empty array"

    ids = [entry.get("id") for entry in entries]
    assert len(ids) == len(set(ids)), "search-index.json has duplicate ids"
    for entry in entries:
        for key in ("id", "title", "url", "kind", "text"):
            assert entry.get(key), f"search index entry is missing {key}: {entry}"
        assert entry["url"].startswith("/"), f"search index URL must be site-relative: {entry['url']}"

    urls = {entry["url"] for entry in entries}
    # Every published page is searchable, including the per-rule pages. Meta-refresh stubs and the
    # 404 are explicitly out of scope: they carry sitemap: false.
    searchable = [page for page in pages if page.get("sitemap") != "false"]
    missing = sorted({page["url"] for page in searchable} - urls)
    assert not missing, f"search-index.json omits published pages: {', '.join(missing[:5])}"

    # Every rule card is a hit that lands on its anchor on /issues/, not just on the index.
    rule_pages = [page for page in pages if re.fullmatch(r"/issues/[a-z0-9-]+/", page["url"])]
    for page in rule_pages:
        anchor = page["url"].strip("/").split("/")[-1]
        assert f"/issues/#{anchor}" in urls, f"search-index.json has no hit for /issues/#{anchor}"
        hit = next(entry for entry in entries if entry["url"] == f"/issues/#{anchor}")
        assert hit["id"] == anchor.upper(), f"rule hit id must be the rule id: {hit}"

    # Every page section a reader can link to must be a hit too, so "suppression" lands on the anchor.
    for page in pages:
        body = Path(str(page["path"])).read_text(encoding="utf-8", errors="ignore")
        for anchor in re.findall(r'<section[^>]*\bid="([a-z0-9-]+)"', body):
            assert f"{page['url']}#{anchor}" in urls, f"search-index.json has no hit for {page['url']}#{anchor}"

    header = (DOCS / "_includes/site-header.html").read_text(encoding="utf-8")
    assert 'id="searchDialog"' in header, "the header must render the search palette"
    assert 'id="searchOpen"' in header, "the header must render the search trigger"
    assert "aria-keyshortcuts=\"Meta+K Control+K\"" in header, "the trigger must advertise the shortcut"
    script = (DOCS / "assets/js/site.js").read_text(encoding="utf-8")
    assert "assets/search-index.json" in script, "site.js must load the generated corpus"
    assert "'/issues/'" in script and "encodeURIComponent" in script, "the palette needs the issues filter fallback"


def check_404_and_redirects(pages: list[dict[str, str]]) -> int:
    """The old /rules/ scheme has to reach the new anchors, and the 404 has to be a real page."""
    not_found = DOCS / "404.html"
    assert not_found.is_file(), "docs/404.html is missing"
    data = front_matter(not_found)
    assert data.get("sitemap") == "false", "404.html must not be in the sitemap"
    assert data.get("layout") == "default", "404.html must wear the site chrome"
    text = not_found.read_text(encoding="utf-8")
    assert "issues/#" in text, "404.html must forward /rules/ URLs to /issues/#<anchor>"
    assert "site.data.redirects" in text, "404.html must read the generated redirect map"
    assert 'id="notFoundQuery"' in text, "404.html must offer the rule filter as a fallback"
    assert "noindex" in (DOCS / "_layouts/default.html").read_text(encoding="utf-8"), \
        "the layout must emit noindex for sitemap: false pages"

    redirects_path = DOCS / "_data/redirects.json"
    assert redirects_path.is_file(), "docs/_data/redirects.json is missing"
    redirects = json.loads(redirects_path.read_text(encoding="utf-8"))
    assert isinstance(redirects, list) and redirects, "the redirect map is empty"
    by_from = {}
    for entry in redirects:
        assert set(entry) == {"from", "to"}, f"malformed redirect entry: {entry}"
        assert entry["from"] not in by_from, f"duplicate redirect source: {entry['from']}"
        by_from[entry["from"]] = entry["to"]

    config = site_config()
    base = config["baseurl"]
    rule_pages = [page for page in pages if re.fullmatch(r"/issues/[a-z0-9-]+/", page["url"])]
    assert len(redirects) == len(rule_pages) * 2, (
        f"expected two legacy URLs per rule page ({len(rule_pages) * 2}), found {len(redirects)}")

    for page in rule_pages:
        anchor = page["url"].strip("/").split("/")[-1]
        rule_id = page.get("rule_id", anchor.upper())
        target = f"{base}/issues/#{anchor}"
        for source, stub in ((f"{base}/rules/{anchor}/", DOCS / "rules" / anchor / "index.html"),
                             (f"{base}/rules/{rule_id}.html", DOCS / "rules" / f"{rule_id}.html")):
            assert by_from.get(source) == target, f"redirect map: {source} -> {by_from.get(source)}, expected {target}"
            assert stub.is_file(), f"missing forwarding stub {stub.relative_to(DOCS)}"
            body = stub.read_text(encoding="utf-8")
            assert f'url={SITE_ORIGIN}{target}' in body, f"{stub} does not refresh to {target}"
            assert f'href="{SITE_ORIGIN}{target}"' in body, f"{stub} does not link to {target}"
            assert "noindex" in body, f"{stub} must stay out of the index"

    return len(rule_pages)


def check_cross_references(pages: list[dict[str, str]], rule_pages: list[dict[str, str]]) -> None:
    """A rule page that links nowhere is a dead end: it must reach the tuning docs and a sibling."""
    tuning = ("configuration", "flags", "suppression", "baseline")
    index = next(page for page in pages if page["url"] == "/issues/")
    index_html = Path(str(index["path"])).read_text(encoding="utf-8")
    cards = len(re.findall(r'class="rule-card"', index_html))
    tuned = index_html.count('class="rule-card__tune"')
    assert tuned == cards, f"every rule card needs a tuning row ({tuned} of {cards})"

    for page in rule_pages:
        anchor = page["url"].strip("/").split("/")[-1]
        html = Path(str(page["path"])).read_text(encoding="utf-8")
        for target in tuning:
            assert f"reference/#{target}" in html, f"{page['url']} does not link reference/#{target}"
        siblings = re.search(r'class="rule-card__siblings"(.*?)</p>', html, re.S)
        assert siblings, f"{page['url']} has no sibling row"
        hrefs = re.findall(r'href="\.\./([a-z0-9-]+)/"', siblings.group(1))
        hrefs = [href for href in hrefs if href != anchor]
        assert hrefs, f"{page['url']} links no sibling rule"
        for href in hrefs:
            assert (DOCS / "issues" / href / "index.html").is_file(), (
                f"{page['url']} links a missing sibling page: {href}")


def check_compare(pages: list[dict[str, str]]) -> None:
    """The evaluation page has to answer the comparison query with a table, not a paragraph."""
    page = next((page for page in pages if page["url"] == "/compare/"), None)
    assert page, "docs/compare/index.html is missing"
    assert page.get("nav") == "compare", "the comparison page must own the nav slot"
    assert page.get("sitemap") != "false", "/compare/ must be indexable"
    html = Path(str(page["path"])).read_text(encoding="utf-8")
    rows = html.count("<tr")
    assert rows >= 8, f"/compare/ needs at least 7 table rows (header + 6 comparisons), found {rows}"
    assert "does not" in html.lower(), "/compare/ must state what the tool does not do"
    header = (DOCS / "_includes/site-header.html").read_text(encoding="utf-8")
    assert "/compare/" in header, "the main nav must link /compare/"
    home = (DOCS / "index.html").read_text(encoding="utf-8")
    assert "/compare/" in home, "the home page must link /compare/"


def check_verify(pages: list[dict[str, str]]) -> None:
    """The reproduction page must quote output the shipped jar actually prints, and be reachable."""
    page = next((page for page in pages if page["url"] == "/verify/"), None)
    assert page, "docs/verify/index.html is missing"
    assert page.get("sitemap") != "false", "/verify/ must be indexable"
    html = Path(str(page["path"])).read_text(encoding="utf-8")
    assert html.count("<pre>") >= 3, "/verify/ needs the download, run and expected-output blocks"
    assert "sha256sum -c SHA256SUMS.txt" in html, "/verify/ must check the published checksums"
    assert "Total Violations: 10 (4 Errors, 5 Warnings, 1 Info)" in html, \
        "/verify/ must quote the fixture's real console total"
    assert "GATE FAILED" in html, "/verify/ must state the expected verdict"
    assert "validation/reactor" in html, "/verify/ must name the fixture it runs"

    home = (DOCS / "index.html").read_text(encoding="utf-8")
    assert "/verify/" in home, "the home page must link /verify/"
    footer = (DOCS / "_includes/site-footer.html").read_text(encoding="utf-8")
    assert "/verify/" in footer, "the footer's Documentation column must link /verify/"

    demo = (DOCS / "demo/index.html").read_text(encoding="utf-8")
    assert "demo-fixture-note" in demo, "the sample report must say it is a fixture"
    assert "not a client project" in demo, "the sample report must disown client-project status"
    assert "../verify/" in demo, "the sample report must link to the reproduction page"
    demo_script = (Path(__file__).resolve().parent / "build-demo-report.sh").read_text(encoding="utf-8")
    assert "demo-fixture-note" in demo_script, "regenerating the demo must re-add the banner"


def check_how_it_works(pages: list[dict[str, str]]) -> None:
    """The pipeline page is the only place that says what the tool cannot see: it must be linked and complete."""
    page = next((page for page in pages if page["url"] == "/how-it-works/"), None)
    assert page, "docs/how-it-works/index.html is missing"
    assert page.get("sitemap") != "false", "/how-it-works/ must be indexable, or jekyll-sitemap drops it"
    assert page.get("nav") == "how", "the pipeline page must own the nav slot it highlights"
    assert page.get("description"), "/how-it-works/ has no meta description"
    html = Path(str(page["path"])).read_text(encoding="utf-8")

    # The page is the nav's sixth entry: a page nobody can reach is not documentation.
    header = (DOCS / "_includes/site-header.html").read_text(encoding="utf-8")
    assert 'href="{{ site.baseurl }}/how-it-works/"' in header, "the main nav must link /how-it-works/"
    footer = (DOCS / "_includes/site-footer.html").read_text(encoding="utf-8")
    assert 'href="{{ site.baseurl }}/how-it-works/"' in footer, \
        "the footer's Documentation column must link /how-it-works/"

    # One section per pipeline stage, in order, each with a heading a reader can scan.
    stages = ("pipeline", "discovery", "inventory", "parse", "graph", "rules",
              "suppression", "reports", "trace", "limits")
    for anchor in stages:
        section = re.search(r'<section id="' + anchor + r'">(.*?)</section>', html, re.S)
        assert section, f"/how-it-works/ has no #{anchor} section"
        assert re.search(r"<h2>", section.group(1)), f"/how-it-works/#{anchor} has no heading"

    # Every stage has to name the code that implements it: an uncited pipeline is a story.
    for stage_class in ("ProjectDiscoveryEngine", "FileInventory", "JavaSourceParser",
                        "HtlScanner", "OsgiConfigParser", "ReferenceGraphBuilder",
                        "RuleCatalog", "RuleEvaluator", "InlineSuppressions",
                        "BaselineFilter", "GateVerdict", "ReportFormat"):
        assert stage_class in html, f"/how-it-works/ never names {stage_class}"

    # The honest limits are the reason the page exists; all three must survive an edit.
    limits = html[html.find('id="limits"'):]
    for limit, citation in (("inter-procedural", "resolveInjection"),
                            ("Supertype chains that leave the tree", "resolveThroughSuperType"),
                            ("Session-based services", "AemDead003ARule")):
        assert limit.lower() in limits.lower(), f"/how-it-works/ dropped the limit: {limit}"
        assert citation in limits, f"the '{limit}' limit does not cite the class that draws it"

    # jekyll-sitemap derives its URL set from the source tree, so this asserts the page will be in it.
    config = site_config()
    base = config["url"] + config["baseurl"]
    indexable = [p for p in pages if p.get("sitemap") != "false"]
    assert base + "/how-it-works/" in {base + p["url"] for p in indexable}, \
        "/how-it-works/ would be absent from the generated sitemap"


def check_home_families(pages: list[dict[str, str]]) -> None:
    """The overview's family table is derived from the generated catalogue, not written from memory."""
    home = next(page for page in pages if page["url"] == "/")
    index = next(page for page in pages if page["url"] == "/issues/")
    issues_html = Path(str(index["path"])).read_text(encoding="utf-8")
    home_html = Path(str(home["path"])).read_text(encoding="utf-8")

    cards = re.findall(r'<article class="rule-card"(?![^>]*rule-card--page)[^>]*data-family="([A-Z0-9]+)"', issues_html)
    assert cards, "the /issues/ index has no rule cards"
    counts: dict[str, int] = {}
    for family in cards:
        counts[family] = counts.get(family, 0) + 1

    # Every generated family section must own an anchor the home page can link to.
    for family in counts:
        assert f'id="family-{family.lower()}"' in issues_html, f"/issues/ has no #family-{family.lower()} section"

    start = home_html.find("<h2>Every finding explains itself</h2>")
    assert start >= 0, "the overview no longer has the 'Every finding explains itself' section"
    section = home_html[start:home_html.find("</section>", start)]
    rows = dict(re.findall(
        r'<td class="mono">([A-Z0-9]+)</td><td class="mono">(\d+)</td>', section))
    assert rows, "the overview's family table has no rows"

    assert set(rows) == set(counts), (
        f"overview families {sorted(rows)} do not match the catalogue {sorted(counts)}")
    for family, count in counts.items():
        assert int(rows[family]) == count, (
            f"overview says {family} has {rows[family]} rules, the catalogue has {count}")
        assert f'/issues/#family-{family.lower()}"' in section, (
            f"overview family {family} does not link its catalogue anchor")

    words = {1: "One", 2: "Two", 3: "Three", 4: "Four", 5: "Five", 6: "Six", 7: "Seven",
             8: "Eight", 9: "Nine", 10: "Ten", 11: "Eleven", 12: "Twelve"}
    assert len(counts) in words, f"no spelled-out count for {len(counts)} families"
    assert f"{words[len(counts)]} rule families" in home_html, (
        f"the overview must say '{words[len(counts)]} rule families', not a stale number")
    assert "AEM-A11Y" not in home_html or "A11Y" in rows, "accessibility rules are invisible from the front page"
    assert "AEM-WF" not in home_html or "WF" in rows, "workflow rules are invisible from the front page"


def check_cli_reference(pages: list[dict[str, str]]) -> None:
    """Every option the parser declares is documented, and every documented flag exists."""
    page = next((page for page in pages if page["url"] == "/reference/"), None)
    assert page, "docs/reference/index.html is missing"
    html = Path(str(page["path"])).read_text(encoding="utf-8")
    table = html[html.find('id="flags"'):html.find('id="formats"')]
    assert table, "the reference has no flags section"

    source = (Path(__file__).resolve().parent.parent
              / "aem-analyser-cli/src/main/java/io/github/rohithv16/aem/analyser/cli/AnalyserCli.java")
    assert source.is_file(), f"cannot read the CLI source at {source}"
    declared: set[str] = set()
    source_text = source.read_text(encoding="utf-8")
    for names in re.findall(r"@Option\(names = (\{[^}]*\}|\"[^\"]*\")", source_text):
        declared.update(re.findall(r'"(--[a-z0-9-]+)"', names))

    missing = sorted(name for name in declared
                     if name not in table and f"--[no-]{name[2:]}" not in table)
    assert not missing, f"the flags table omits parser options: {', '.join(missing)}"

    # --no-html is a real option; --no-sonar/--no-cache are picocli negations of a negatable one.
    negations = {"--no-sonar", "--no-cache", "--no-html", "--help", "--version"}
    documented = set(re.findall(r"(?<![\w-])(--[a-z][a-z0-9-]+)", table))
    unknown = sorted(documented - declared - negations)
    assert not unknown, f"the flags table documents options the parser does not have: {', '.join(unknown)}"

    for name in ("--[no-]cache", "--debug", "--group-by", "--report-epoch", "SOURCE_DATE_EPOCH"):
        assert name in table, f"the flags table omits {name}"
    assert "--no-cache" in table and "cold parse" in table, "--no-cache needs its description"
    assert "byte-identical" in table, "--report-epoch must explain reproducibility"
    assert "SOURCE_DATE_EPOCH" in table and "--report-epoch" in table, "the env var must be documented"

    assert "One id has no per-line hook" in html, (
        "only AEM-DUP-010 has no suppression hook; AEM-QUAL-006 is not one")
    assert "Two ids have no suppression hook" not in html
    assert "AEM-QUAL-006" in html and "suppresses the" in html, (
        "the reference must say a retired id's directive still suppresses its replacement")
    assert "<td class=\"mono\">3</td>" in html, "the reference must document exit 3"

    issues_html = Path(str(next(p for p in pages if p["url"] == "/issues/")["path"])) \
        .read_text(encoding="utf-8")
    for family in sorted(set(re.findall(r'data-family="([A-Z0-9]+)"', issues_html))):
        assert f'/issues/#family-{family.lower()}"' in html, (
            f"the reference's family shortcuts omit {family}")


def check_getting_started(pages: list[dict[str, str]]) -> None:
    """The onboarding page quotes a run the build really prints and teaches the real exit codes."""
    page = next((page for page in pages if page["url"] == "/getting-started/"), None)
    assert page, "docs/getting-started/index.html is missing"
    html = Path(str(page["path"])).read_text(encoding="utf-8")

    assert "Total Violations: 10 (4 Errors, 5 Warnings, 1 Info)" in html, (
        "getting-started must quote the fixture's real console total")
    assert "Execution Time" not in html, "the build prints no Execution Time line"
    assert "1 Infos" not in html, "the build pluralises 1 as Info"
    assert "GATE FAILED: 4 error-severity findings detected." in html, "the quoted tail must be real"
    assert "console output · head" in html and "console output · tail" in html, (
        "the sample is a head and a tail, not a closing total")

    for code, phrase in (("2", "Usage error or unreadable input"),
                         ("3", "Internal error")):
        assert re.search(rf'<td class="mono">{code}</td>\s*<td>{re.escape(phrase)}', html), (
            f"the exit-code table must have a row for {code} ({phrase})")
    assert "Exit code 3" in html, "troubleshooting must name exit 3"
    assert "three-module" not in html, "the fixture has four modules"
    assert "four-module fixture" in html

    assert 'id="one-verdict"' in html, "the build pages must state the three-entry-point contract"
    contract = html[html.find('id="one-verdict"'):]
    for entry in ("aem-analyser", "mvn …:check", "aemAnalyserCheck", ".aem-analyser.yml",
                  ".aem-analyser-baseline.json"):
        assert entry in contract, f"the contract section never mentions {entry}"

    assert "io.github.rohithv16.aem-analyser" in html, "the Gradle plugin id must be on the build page"
    assert "aemAnalyserCheck" in html and "1.1.0" in html, "the Gradle section needs its task and version"
    assert "GitHub Packages" in html and "gpr.key" in html, "the Gradle route needs its registry credentials"
    assert "build/aem-analyser/aem-analyser.sarif" in html, "the Gradle section must name its reports"


def check_ci_recipes(pages: list[dict[str, str]]) -> None:
    """The CI page has to be reachable, platform-complete and quote the reports the jar writes."""
    page = next((page for page in pages if page["url"] == "/ci-recipes/"), None)
    assert page, "docs/ci-recipes/index.html is missing"
    assert page.get("sitemap") != "false", "/ci-recipes/ must be indexable, or jekyll-sitemap drops it"
    assert page.get("layout") == "default", "/ci-recipes/ must wear the canonical layout"
    assert page.get("nav") == "ci", "/ci-recipes/ must own the nav slot it highlights"
    assert page.get("description"), "/ci-recipes/ has no meta description"
    html = Path(str(page["path"])).read_text(encoding="utf-8")

    # Reachable from the main nav and from the page a reader arrives on before CI.
    header = (DOCS / "_includes/site-header.html").read_text(encoding="utf-8")
    assert 'href="{{ site.baseurl }}/ci-recipes/"' in header, "the main nav must link /ci-recipes/"
    footer = (DOCS / "_includes/site-footer.html").read_text(encoding="utf-8")
    assert "/ci-recipes/" in footer, "the footer's Documentation column must link /ci-recipes/"
    start = (DOCS / "getting-started/index.html").read_text(encoding="utf-8")
    assert "/ci-recipes/" in start, "getting-started's CI section must link /ci-recipes/"
    reference = (DOCS / "reference/index.html").read_text(encoding="utf-8")
    assert "/ci-recipes/" in reference, "the CLI reference's format table must link /ci-recipes/"

    # Five consumers, five sections. A platform without its own section is a platform without a recipe.
    for anchor, platform in (("github-actions", "GitHub Actions"), ("gitlab-ci", "GitLab CI"),
                             ("jenkins", "Jenkins"), ("azure-pipelines", "Azure Pipelines"),
                             ("sonar", "SonarQube")):
        section = re.search(r'<section id="' + anchor + r'">(.*?)</section>', html, re.S)
        assert section, f"/ci-recipes/ has no #{anchor} section"
        assert re.search(r"<h2>", section.group(1)), f"/ci-recipes/#{anchor} has no heading"
        assert platform in section.group(1), f"/ci-recipes/#{anchor} never names {platform}"

    # The wiring that makes each recipe work has to be the real one, not a paraphrase.
    for needle in (
        "RohithV16/aem-code-analyser@v1",
        "security-events: write",
        "upload-sarif",
        "io.github.rohithv16:aem-analyser-maven-plugin:1.0.10:check",
        "codequality: target/aem-analyser/gitlab-code-quality.json",
        "junit: target/aem-analyser/aem-analyser-junit.xml",
        "junit 'target/aem-analyser/aem-analyser-junit.xml'",
        "sh install.sh --version 1.0.10",
        "failOnStderr: false",
        "sonar.externalIssuesReportPaths=target/sonar/sonar-aem-analyser-report.json",
    ):
        assert needle in html, f"/ci-recipes/ never shows {needle}"

    # The artifact names are the tool's fixed ReportFormat file names.
    for artifact in ("github-annotations.txt", "gitlab-code-quality.json",
                     "aem-analyser-junit.xml", "azure-pipelines.log",
                     "sonar-aem-analyser-report.json"):
        assert artifact in html, f"/ci-recipes/ never names {artifact}"

    # Quoted report shapes: counts, fingerprint and logging-command syntax come from a real run.
    unescaped = unescape(html)
    for quote in (
        '<testsuite name="aem-code-analyser" tests="10" failures="9" errors="0" skipped="1" time="0">',
        '"fingerprint" : "04396f442de043c3"',
        '"engineId": "aem-code-analyser"',
        "##vso[task.logissue type=warning;sourcepath=bundle/src/main/java/com/acme/servlet/OneServlet.java;linenumber=4;columnnumber=1;code=AEM-QUAL-001]",
        "::warning file=bundle/src/main/java/com/acme/servlet/OneServlet.java,line=4,col=1,title=AEM-QUAL-001::",
    ):
        assert quote in unescaped, f"/ci-recipes/ does not quote the real report line: {quote}"

    # The gate-policy section is the opinionated half: ERROR first, WARNING as a ratchet.
    policy = re.search(r'<section id="gate-policy">(.*?)</section>', html, re.S)
    assert policy, "/ci-recipes/ has no #gate-policy section"
    text = policy.group(1)
    assert "<h2>" in text, "/ci-recipes/#gate-policy has no heading"
    for claim in ("--fail-on ERROR", "--update-baseline", "WARNING", "--max-warnings",
                  "--fail-on NONE", "aem-analyser-disable-next-line", "enabled: false"):
        assert claim in text, f"/ci-recipes/#gate-policy never mentions {claim}"
    assert "5 warning(s) exceed --max-warnings 1." in text, (
        "/ci-recipes/#gate-policy must quote the threshold failure")
    assert "GATE NOT ENFORCED" in text, (
        "/ci-recipes/#gate-policy must quote the report-only verdict")
    assert "findings at or above --fail-on WARNING detected." in text, (
        "/ci-recipes/#gate-policy must quote the WARNING gate")
    assert "evaluateGate" in text, "the policy must cite the method that decides the verdict"

    # jekyll-sitemap derives its URL set from the source tree, so this asserts the page will be in it.
    config = site_config()
    base = config["url"] + config["baseurl"]
    indexable = [p for p in pages if p.get("sitemap") != "false"]
    assert base + "/ci-recipes/" in {base + p["url"] for p in indexable}, (
        "/ci-recipes/ would be absent from the generated sitemap")


def check_mcp_tags(pages: list[dict[str, str]]) -> None:
    """The tag roster an MCP client reads must be the registry's, and `cloud` is not one."""
    index = next(page for page in pages if page["url"] == "/issues/")
    issues_html = Path(str(index["path"])).read_text(encoding="utf-8")
    tags: set[str] = set()
    for raw in re.findall(r"· tags ([^·]+) ·", issues_html):
        tags.update(tag.strip() for tag in raw.split(",") if tag.strip())
    assert "aem-cloud" in tags and "accessibility" in tags, "the generated pages lost their tag roster"

    reference_page = next(page for page in pages if page["url"] == "/reference/")
    reference = Path(str(reference_page["path"])).read_text(encoding="utf-8")
    mcp = reference[reference.find('id="mcp"'):reference.find('id="exit-codes"')]
    row = re.search(r'<td class="mono">list_rules</td>.*?</tr>', mcp, re.S)
    assert row, "the MCP table has no list_rules row"
    tag_zone = row.group(0).split("Tags are the registry's values:")[1].split("An unknown tag")[0]
    documented = set(re.findall(r"<code>([a-z0-9-]+)</code>", tag_zone))
    assert "aem-cloud" in documented, "the MCP section must advertise the real Cloud tag"
    assert "cloud" not in documented, "`cloud` is not a registry tag; the tag is `aem-cloud`"
    unknown = sorted(documented - tags)
    assert not unknown, f"the MCP section documents tags the registry does not have: {unknown}"


def main() -> int:
    config = site_config()
    pages = published_pages()
    rule_pages = check_structure(pages)
    check_structured_data()
    check_fonts()
    check_search_index(pages)
    redirects = check_404_and_redirects(pages)
    check_cross_references(pages, rule_pages)
    check_compare(pages)
    check_verify(pages)
    check_how_it_works(pages)
    check_home_families(pages)
    check_cli_reference(pages)
    check_getting_started(pages)
    check_ci_recipes(pages)
    check_mcp_tags(pages)

    base = config["url"] + config["baseurl"]
    indexable = [p for p in pages if p.get("sitemap") != "false"]
    urls = sorted({base + p["url"] for p in indexable})

    print(f"pages published:            {len(indexable)}")
    print(f"rule pages under /issues/:  {len(rule_pages)}")
    print(f"distinct rule page titles:  {len({p['title'] for p in rule_pages})}")
    print(f"sitemap URLs:               {len(urls)}")
    print(f"legacy /rules/ forwards:    {redirects} rules -> {redirects * 2} stubs, 404 excluded from the sitemap")
    for url in urls:
        if "/issues/aem-" in url:
            print(f"  {url}")
    print("structured data:            SoftwareApplication + TechArticle + BreadcrumbList, all blocks parse as JSON")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except AssertionError as failure:
        print(f"FAIL: {failure}", file=sys.stderr)
        sys.exit(1)
