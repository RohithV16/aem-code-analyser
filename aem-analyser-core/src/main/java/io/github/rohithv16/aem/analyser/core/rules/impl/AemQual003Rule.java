package io.github.rohithv16.aem.analyser.core.rules.impl;

import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.graph.node.OSGiComponentNode;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.RuleContext;
import io.github.rohithv16.aem.analyser.core.rules.RuleEvaluator;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Rule AEM-QUAL-003 — Whiteboard Sling Scheduler Usage (Adobe Cloud Manager AMSCORE-554).
 *
 * <p>Flags OSGi components registering as whiteboard schedulers via {@code scheduler.expression}
 * or {@code scheduler.period}. In AEM as a Cloud Service, whiteboard schedulers do not guarantee
 * single execution across dynamically scaling author/publish pod clusters.
 */
public final class AemQual003Rule implements RuleEvaluator {

    /**
     * The only field types that identify a whiteboard Sling scheduler.
     *
     * <p>A name suffix is not a signal: {@code PurgeScheduler} or
     * {@code ContentSyncReplicationResultPurgeScheduler} are ordinary project service
     * interfaces that merely happen to end in {@code Scheduler}. The bare simple names are
     * accepted because the parser leaves a type unqualified only when it cannot resolve it,
     * in which case {@code Scheduler} can still only be the Sling type.
     */
    private static final Set<String> WHITEBOARD_SCHEDULER_TYPES = Set.of(
            "org.apache.sling.commons.scheduler.Scheduler",
            "org.apache.sling.commons.scheduler.ScheduleOptions",
            "Scheduler",
            "ScheduleOptions");

    @Override
    public String getRuleId() {
        return RuleId.AEM_QUAL_003.id();
    }

    @Override
    public List<Violation> evaluate(RuleContext context) {
        List<Violation> violations = new ArrayList<>();
        for (OSGiComponentNode component : context.components()) {
            String matchingDetail = null;
            for (String prop : component.getComponentProperties()) {
                String lower = prop.toLowerCase().strip();
                if (lower.contains("scheduler")
                        && (lower.contains("expression") || lower.contains("period")
                        || lower.contains("concurrent"))) {
                    matchingDetail = prop;
                    break;
                }
            }

            if (matchingDetail == null) {
                matchingDetail = component.getDeclaredFields().stream()
                        .map(OSGiComponentNode.DeclaredField::typeName)
                        .filter(type -> type != null && WHITEBOARD_SCHEDULER_TYPES.contains(type.strip()))
                        .findFirst()
                        .map(type -> "field " + type)
                        .orElse(null);
            }

            boolean implementsSchedulerOptions = component.getInterfaces().stream()
                    .anyMatch(i -> i.endsWith("ScheduleOptions"))
                    || component.getServiceInterfaces().stream()
                    .anyMatch(i -> i.endsWith("ScheduleOptions"));

            if (matchingDetail != null || implementsSchedulerOptions) {
                String detail = matchingDetail != null ? matchingDetail : "ScheduleOptions";
                String relPath = relativePath(context, component.getFilePath());
                int line = component.getSourceLocation() != null ? component.getSourceLocation().line() : 1;
                violations.add(new Violation(
                        RuleId.AEM_QUAL_003.id(),
                        RuleId.AEM_QUAL_003.defaultLevel(),
                        "SLING_SCHEDULER_USAGE",
                        String.format("OSGi component '%s' registers a whiteboard Sling scheduler ('%s'). In AEM as a Cloud Service, whiteboard schedulers do not guarantee execution across auto-scaling pod clusters (AMSCORE-554).",
                                component.getComponentClassFqn(), detail),
                        relPath,
                        new TextRegion(line, 1, line, 1),
                        detail,
                        "Refactor to use Sling Scheduled Jobs (org.apache.sling.event.jobs.JobManager) which provide cluster-aware distributed execution locks.",
                        List.of()
                ));
            }
        }
        return violations;
    }

    private String relativePath(RuleContext context, Path path) {
        return context.relativePath(path);
    }
}
