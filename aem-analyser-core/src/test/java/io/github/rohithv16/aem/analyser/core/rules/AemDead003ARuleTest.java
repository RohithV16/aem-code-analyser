package io.github.rohithv16.aem.analyser.core.rules;

import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraph;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraphBuilder;
import io.github.rohithv16.aem.analyser.core.model.graph.node.OSGiComponentNode;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.parser.java.JavaSourceParser;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemDead003ARule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AEM-DEAD-003A must not call a framework-invoked whiteboard SPI an unused service: a Sling
 * {@code AdapterFactory} is discovered and called by the {@code AdapterManager} through
 * {@code adaptTo}, so no component ever injects it.
 */
class AemDead003ARuleTest {

    @TempDir
    Path root;

    private List<Violation> evaluate(String name, String source) throws Exception {
        Path file = root.resolve(name + ".java");
        Files.writeString(file, source);
        OSGiComponentNode component = new JavaSourceParser().parse(file).components().get(0);
        ReferenceGraph graph = new ReferenceGraph();
        graph.addVertex(component);
        ReferenceGraphBuilder.GraphBuildResult result = new ReferenceGraphBuilder.GraphBuildResult(
                graph, Collections.emptySet(), Collections.emptySet(),
                Map.of(component.getComponentClassFqn(), component),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                List.of(), List.of(), List.of(), List.of(), null);
        RuleContext context = new RuleContext(graph, result, Collections.emptySet(), null,
                Collections.emptySet(), root);
        return new AemDead003ARule().evaluate(context);
    }

    @Test
    void adapterFactoryIsAFrameworkEntryPoint() throws Exception {
        List<Violation> violations = evaluate("GenericListAdapter", """
                package com.example;
                import org.apache.sling.api.adapter.AdapterFactory;
                import org.osgi.service.component.annotations.Component;
                @Component(service = AdapterFactory.class, property = {
                        AdapterFactory.ADAPTABLE_CLASSES + "=org.apache.sling.api.resource.Resource",
                        AdapterFactory.ADAPTER_CLASSES + "=java.util.List"})
                public class GenericListAdapter implements AdapterFactory {
                    public <AdapterType> AdapterType getAdapter(Object adaptable, Class<AdapterType> type) {
                        return null;
                    }
                }
                """);

        assertTrue(violations.isEmpty(),
                () -> "AdapterFactory is invoked by the AdapterManager, not injected: " + violations);
    }

    @Test
    void adapterFactoryWithoutExplicitServiceIsStillExempt() throws Exception {
        List<Violation> violations = evaluate("ImplicitAdapterFactory", """
                package com.example;
                import org.apache.sling.api.adapter.AdapterFactory;
                import org.osgi.service.component.annotations.Component;
                @Component
                public class ImplicitAdapterFactory implements AdapterFactory {
                    public <AdapterType> AdapterType getAdapter(Object adaptable, Class<AdapterType> type) {
                        return null;
                    }
                }
                """);

        assertTrue(violations.isEmpty(),
                () -> "The implemented AdapterFactory interface is the exposed service: " + violations);
    }

    /** The twin: a plain unreferenced business service must still be reported. */
    @Test
    void unreferencedBusinessServiceIsStillReported() throws Exception {
        List<Violation> violations = evaluate("AcmeService", """
                package com.example;
                import org.osgi.service.component.annotations.Component;
                @Component(service = AcmeService.class)
                public class AcmeService {
                    public String name() { return "acme"; }
                }
                """);

        assertEquals(1, violations.size(), () -> "a dead business service is still dead: " + violations);
        assertEquals("UNUSED_OSGI_SERVICE", violations.get(0).subtype());
    }

    /**
     * Real code: a scheduler that registers its Sling job in {@code @Activate} and also exposes itself
     * as a service for the console. Nothing injects it, but it runs on every start — deleting it (what
     * the finding recommends) would stop scheduled publication.
     */
    @Test
    void immediateSchedulerWithActivateMethodIsNotDead() throws Exception {
        List<Violation> violations = evaluate("ScheduledPublication", """
                package com.example;
                import org.apache.sling.event.jobs.JobManager;
                import org.osgi.service.component.annotations.Activate;
                import org.osgi.service.component.annotations.Component;
                import org.osgi.service.component.annotations.Reference;
                @Component(service = ScheduledPublication.class, immediate = true)
                public class ScheduledPublication {
                    @Reference
                    private JobManager jobManager;
                    @Activate
                    protected void activate() {
                        jobManager.createJob("com/example/publish").schedule().cron("0 0 0 * * ?");
                    }
                }
                """);

        assertTrue(violations.isEmpty(),
                () -> "an immediate component with its own activation entry point is not dead code: "
                        + violations);
    }

    /** The twin: immediate activation without a lifecycle method is not an entry point. */
    @Test
    void immediateServiceWithoutLifecycleMethodIsStillReported() throws Exception {
        List<Violation> violations = evaluate("ImmediateHelper", """
                package com.example;
                import org.osgi.service.component.annotations.Component;
                @Component(service = ImmediateHelper.class, immediate = true)
                public class ImmediateHelper {
                    public String name() { return "helper"; }
                }
                """);

        assertEquals(1, violations.size(), () -> "immediate alone is not an entry point: " + violations);
    }

    /** The twin: a lifecycle method in a non-immediate component never runs without a consumer. */
    @Test
    void nonImmediateServiceWithLifecycleMethodIsStillReported() throws Exception {
        List<Violation> violations = evaluate("LazyConfigured", """
                package com.example;
                import org.osgi.service.component.annotations.Activate;
                import org.osgi.service.component.annotations.Component;
                @Component(service = LazyConfigured.class)
                public class LazyConfigured {
                    @Activate
                    protected void activate() { }
                }
                """);

        assertEquals(1, violations.size(),
                () -> "a lazy component with no consumer is never activated: " + violations);
    }
}
