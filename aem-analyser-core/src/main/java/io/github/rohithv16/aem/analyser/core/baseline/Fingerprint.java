package io.github.rohithv16.aem.analyser.core.baseline;

import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Stable finding identity used by baselines, SARIF {@code partialFingerprints}, the GitLab
 * Code Climate exporter and the JSON report.
 *
 * <p>The fingerprint deliberately excludes line and column so moving code does not invalidate a
 * baseline, but it must keep everything that identifies <em>which</em> finding it is. The message
 * is therefore hashed verbatim: earlier versions normalised every digit and quoted string to
 * {@code #}, which collapsed all occurrences of a rule in one file to a single fingerprint (for
 * example every broken HTL reference became {@code '#'}). A baseline then grandfathered a brand
 * new broken reference because it looked identical to an accepted one. Repeated findings with the
 * same message are handled as a multiset by {@link BaselineFilter}, so verbatim messages do not
 * let one entry suppress unlimited duplicates.
 *
 * <p>{@link #of(Violation)} is the <em>baseline</em> identity: two occurrences that differ only by
 * location share it, which is exactly what a multiset baseline needs. Consumer formats cannot
 * express a multiset — GitLab keys code-quality issues by {@code fingerprint} and SARIF code
 * scanning uses {@code partialFingerprints} as the alert identity, so two entries sharing a value
 * are collapsed into one alert. Exporters therefore publish the values from
 * {@link #exportedIdentities(List)}, which keep the baseline value for the first occurrence and
 * append {@code :2}, {@code :3}… to the following ones. Every exporter derives that list from the
 * same ordered findings, so JSON, SARIF and GitLab agree by construction.
 */
public final class Fingerprint {

    private Fingerprint() {
    }

    /** The baseline/multiset identity: {@code ruleId|subtype|path|message}, line-free. */
    public static String of(Violation violation) {
        String raw = violation.ruleId() + "|"
                + (violation.subtype() == null ? "" : violation.subtype()) + "|"
                + normalizePath(violation.filePath()) + "|"
                + (violation.message() == null ? "" : violation.message());
        return sha256(raw).substring(0, 16);
    }

    /**
     * Exported identity per finding, in report order: the baseline value for the first occurrence of
     * a {@code (ruleId, subtype, path, message)} identity and {@code base:occurrence} for the ones
     * that follow, so every entry in a consumer format is unique.
     *
     * <p>The ordinal is assigned by position, not by line, so moving a finding within its file keeps
     * its identity; two runs over an unchanged tree therefore stay byte-identical. Callers pass the
     * findings in the order they publish them ({@link AnalysisReport#violations()} and then
     * {@link AnalysisReport#acceptedViolations()}), so a finding accepted by a baseline keeps the
     * value the JSON/GitLab documents give it and SARIF gives its suppressed result.
     */
    public static List<String> exportedIdentities(List<Violation> findings) {
        Map<String, Integer> occurrences = new HashMap<>();
        List<String> identities = new ArrayList<>(findings.size());
        for (Violation violation : findings) {
            String base = of(violation);
            int occurrence = occurrences.merge(base, 1, Integer::sum);
            identities.add(occurrence == 1 ? base : base + ":" + occurrence);
        }
        return identities;
    }

    /**
     * Normalises only path syntax, never finding identity: backslashes become '/' and a leading
     * {@code ./} is dropped, so the same file reached through different roots hashes the same.
     */
    static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
