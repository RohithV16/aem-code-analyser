#!/usr/bin/env bash
# Entry-point agreement proof for issues #110, #111 and #112.
#
# The contract: every entry point reaches the same verdict on the same committed configuration.
# One fixture (`validation/entry-point-agreement`) holds two ERROR findings — one muted in
# `.aem-analyser.yml`, one accepted in the baseline — and this script asserts the same exit code from
# the CLI, `mvn aem-analyser:check` and `gradle aemAnalyserCheck` in each state, including the
# controls where the flag that makes the tree green is removed:
#
#   1. gate      committed `gate: failOn: NONE` — all three pass with an error finding left
#                control: remove the config — all three fail
#   2. baseline  muted rule + accepted finding — all three pass
#                control A: remove the config — all three fail
#                control B: keep the config, remove the baseline — all three fail
#   3. site      `mvn site`'s goal does not list the muted rule (issue #112)
#
# Usage: scripts/run-entry-point-agreement.sh [cli-jar]
# Needs a Gradle 8.10+ installation: GRADLE_HOME, `gradle` on PATH, or .gradle-dist/ (as the other
# proof scripts use). Everything runs in a temporary copy, so the checkout is never modified.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FIXTURE="$ROOT/validation/entry-point-agreement"
JAR="${1:-$ROOT/aem-analyser-cli/target/aem-analyser-cli.jar}"
GRADLE_VERSION="${GRADLE_VERSION:-8.10}"
REACTOR_VERSION="$(awk -F'[<>]' '/<version>/{print $3; exit}' "$ROOT/pom.xml")"
MAVEN_PLUGIN="io.github.rohithv16:aem-analyser-maven-plugin:${REACTOR_VERSION}:check"
MAVEN_SITE="io.github.rohithv16:aem-analyser-maven-plugin:${REACTOR_VERSION}:aem-analyser"

fail() { printf 'ENTRY-POINT AGREEMENT FAILED: %s\n' "$1" >&2; exit 1; }

[ -f "$JAR" ] || fail "CLI jar not found: $JAR (run 'mvn -DskipTests package' first)"
# The proof runs from a temporary copy, so every path passed to a command must be absolute.
JAR="$(cd "$(dirname "$JAR")" && pwd)/$(basename "$JAR")"

resolve_gradle() {
  if [[ -n "${GRADLE_HOME:-}" && -x "$GRADLE_HOME/bin/gradle" ]]; then
    echo "$GRADLE_HOME/bin/gradle"; return
  fi
  if command -v gradle >/dev/null 2>&1; then command -v gradle; return; fi
  local dist="$ROOT/.gradle-dist/gradle-$GRADLE_VERSION"
  [[ -x "$dist/bin/gradle" ]] || fail "no Gradle: set GRADLE_HOME or install gradle $GRADLE_VERSION"
  echo "$dist/bin/gradle"
}

GRADLE="$(resolve_gradle)"
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/java}"
JAVA_BIN="${JAVA_BIN:-java}"

# The Gradle plugin compiles against the core from ~/.m2, exactly as a consumer resolves it.
( cd "$ROOT" && mvn -B -ntp -q -o -DskipTests install -pl aem-analyser-maven-plugin -am ) \
  || fail "could not install the Maven plugin/core into ~/.m2"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
cp -R "$FIXTURE/." "$WORK/"
# The fixture's settings point at the plugin by relative path (so it runs in place); the copy lives
# elsewhere, so rewrite that one line to the checkout.
sed "s#\.\./\.\./aem-analyser-gradle-plugin#${ROOT}/aem-analyser-gradle-plugin#" \
  "$WORK/settings.gradle.kts" > "$WORK/settings.tmp"
mv "$WORK/settings.tmp" "$WORK/settings.gradle.kts"

COMMITTED_CONFIG="$WORK/.aem-analyser.yml"
# The controls delete the committed file, so keep a copy outside the analysed tree's config name.
COMMITTED_SOURCE="$WORK/.agreement-committed.yml"
MUTE_ONLY_CONFIG="$WORK/.agreement-mute-only.yml"
BASELINE="$WORK/.aem-analyser-baseline.json"
cp "$COMMITTED_CONFIG" "$COMMITTED_SOURCE"
printf 'schemaVersion: 1\nrules:\n  AEM-DUP-001:\n    enabled: false\n' > "$MUTE_ONLY_CONFIG"

use_committed() { cp "$COMMITTED_SOURCE" "$COMMITTED_CONFIG"; }

cli() {
  ( cd "$WORK" && "$JAVA_BIN" -jar "$JAR" . -q --no-sonar --no-color -f TEXT -o "$WORK/cli-out" "$@" )
}
mvn_check() {
  ( cd "$WORK" && mvn -B -ntp -o "$MAVEN_PLUGIN" -Daem-analyser.enableSonar=false "$@" )
}
gradle_check() {
  ( cd "$WORK" && "$GRADLE" --offline --no-daemon --console=plain aemAnalyserCheck "$@" )
}
mvn_site() {
  ( cd "$WORK" && mvn -B -ntp -o "$MAVEN_SITE" -Daem-analyser.enableSonar=false "$@" )
}

expect_exit() {
  local want="$1" label="$2"
  shift 2
  set +e
  "$@" >"$WORK/last.log" 2>&1
  local status=$?
  set -e
  if [ "$status" -ne "$want" ]; then
    tail -n 30 "$WORK/last.log" >&2 || true
    fail "${label}: expected exit ${want}, got ${status}"
  fi
  printf '  %-38s exit %s\n' "$label" "$status"
}

three_expect() {
  local want="$1" state="$2"
  expect_exit "$want" "$state — CLI" cli
  expect_exit "$want" "$state — mvn check" mvn_check
  expect_exit "$want" "$state — gradle aemAnalyserCheck" gradle_check
}

# ── 1. the committed gate decides (issue #110) ────────────────────────────────────────────────
echo "== gate: committed 'failOn: NONE' with a muted rule =="
rm -f "$BASELINE"
use_committed
three_expect 0 "gate"

echo "-- site report does not list the muted rule (issue #112)"
expect_exit 0 "site — mvn aem-analyser" mvn_site
DASHBOARD="$WORK/target/site/aem-analyser-dashboard.html"
[ -s "$DASHBOARD" ] || fail "no site dashboard at $DASHBOARD"
grep -q 'AEM-DUP-001' "$DASHBOARD" \
  && fail "the muted rule is still listed on the site dashboard"
grep -q 'AEM-QUAL-008' "$DASHBOARD" \
  || fail "the site dashboard lost the finding the config did not mute"
printf '  %-38s AEM-DUP-001 absent, AEM-QUAL-008 present\n' "site dashboard"

echo "-- control: the same tree without the committed config"
rm -f "$COMMITTED_CONFIG"
three_expect 1 "gate control (no config)"

# ── 2. the baseline decides, with the rule still muted (issue #111) ───────────────────────────
echo "== baseline: muted rule + accepted finding =="
rm -f "$BASELINE"
cp "$MUTE_ONLY_CONFIG" "$COMMITTED_CONFIG"
# Accept the current findings exactly as a team would: the CLI writes the file, and the other two
# entry points read it. The muted rule is applied before the baseline, so it is not in the file.
expect_exit 0 "baseline written by the CLI" cli --update-baseline --fail-on NONE
[ -s "$BASELINE" ] || fail "the CLI did not write $BASELINE"
three_expect 0 "baseline"

echo "-- control A: without the committed config the muted rule returns"
rm -f "$COMMITTED_CONFIG"
three_expect 1 "baseline control A (no config)"

echo "-- control B: with the config but without the baseline the accepted finding fails"
cp "$MUTE_ONLY_CONFIG" "$COMMITTED_CONFIG"
mv "$BASELINE" "$BASELINE.saved"
three_expect 1 "baseline control B (no baseline)"
grep -q '1 finding(s) at or above ERROR' "$WORK/last.log" \
  || fail "the Gradle control did not name the accepted finding"
mv "$BASELINE.saved" "$BASELINE"

# ── 3. every entry point still passes on the restored fixture ─────────────────────────────────
use_committed
rm -f "$BASELINE"
three_expect 0 "committed state restored"

printf 'Entry-point agreement proof passed: CLI, mvn check and gradle aemAnalyserCheck agree.\n'
