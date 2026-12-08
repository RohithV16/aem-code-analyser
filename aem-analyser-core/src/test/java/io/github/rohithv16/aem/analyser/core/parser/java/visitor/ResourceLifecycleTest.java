package io.github.rohithv16.aem.analyser.core.parser.java.visitor;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import io.github.rohithv16.aem.analyser.core.model.perf.ResourceLeakFinding;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Paired probes for the resolver/session lifecycle. A close anywhere in the method is not a close: the
 * shape that must be reported and the shape that must stay silent differ only in which paths reach it.
 */
class ResourceLifecycleTest {

    private final Path file = Path.of("/mock/project/Service.java");

    private List<ResourceLeakFinding> leaks(String source) {
        CompilationUnit cu = StaticJavaParser.parse(source);
        return new ResourceLeakVisitor().analyze(cu, file).leakFindings();
    }

    private static final String COMPONENT = """
            class Service {
                private ResourceResolverFactory factory;
                private Repository repository;
            """;

    private void assertResolvers(List<ResourceLeakFinding> findings, int expected) {
        long resolvers = findings.stream()
                .filter(finding -> finding.kind() == ResourceLeakFinding.LeakKind.RESOURCE_RESOLVER)
                .count();
        assertEquals(expected, resolvers, () -> "unexpected resolver verdicts: " + findings);
    }

    // ── #132: closed on one path only ────────────────────────────────────────────────────────────

    @Test
    void earlyReturnBeforeCloseIsALeak() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    String read(String path) throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        Resource resource = resolver.getResource(path);
                        if (resource == null) {
                            return null;
                        }
                        resolver.close();
                        return resource.getName();
                    }
                }
                """);

        assertResolvers(findings, 1);
    }

    @Test
    void throwingCallBeforeCloseIsALeak() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    String read(String path) throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        String name = resolver.getResource(path).getName();
                        resolver.close();
                        return name;
                    }
                }
                """);

        assertResolvers(findings, 1);
    }

    @Test
    void reuseOfTheNameAfterCloseLeavesTheSecondResolverOpen() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void twice() throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        resolver.close();
                        resolver = factory.getServiceResourceResolver(null);
                        resolver.commit();
                    }
                }
                """);

        assertResolvers(findings, 1);
    }

    @Test
    void closeInsideABranchDoesNotCoverTheOtherPath() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void maybeClose(boolean fail) throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        if (fail) {
                            resolver.close();
                        }
                        resolver.commit();
                    }
                }
                """);

        assertResolvers(findings, 1);
    }

    @Test
    void closeInTryWithResourcesIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void managed() throws Exception {
                        try (ResourceResolver resolver = factory.getServiceResourceResolver(null)) {
                            resolver.commit();
                        }
                    }
                }
                """);

        assertResolvers(findings, 0);
    }

    @Test
    void closeInFinallyAfterTheAcquisitionIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void closed() throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        try {
                            resolver.commit();
                        } finally {
                            resolver.close();
                        }
                    }
                }
                """);

        assertResolvers(findings, 0);
    }

    @Test
    void linearCloseWithoutEarlyExitIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void linear() throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        resolver.commit();
                        resolver.close();
                    }
                }
                """);

        assertResolvers(findings, 0);
    }

    @Test
    void sessionLogoutOnOnlyOnePathIsALeak() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        Session session = repository.loginService("sub", null);
                        if (!session.getRootNode().hasNodes()) {
                            return;
                        }
                        session.logout();
                    }
                }
                """);

        assertEquals(1, findings.stream()
                .filter(finding -> finding.kind() == ResourceLeakFinding.LeakKind.JCR_SESSION)
                .count(), () -> "logout after an early return is not a logout on every path: " + findings);
    }

    @Test
    void sessionLogoutInFinallyIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        Session session = repository.loginService("sub", null);
                        try {
                            session.getRootNode();
                        } finally {
                            session.logout();
                        }
                    }
                }
                """);

        assertTrue(findings.stream()
                .noneMatch(finding -> finding.kind() == ResourceLeakFinding.LeakKind.JCR_SESSION),
                () -> "A finally logout releases the session: " + findings);
    }

    // ── #114: a same-file cleanup helper is a close ──────────────────────────────────────────────

    @Test
    void closeInFinallyThroughANullSafeHelperIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = null;
                        try {
                            resolver = factory.getServiceResourceResolver(null);
                            resolver.getResource("/content/acme");
                        } finally {
                            closeQuietly(resolver);
                        }
                    }
                    private static void closeQuietly(ResourceResolver resolver) {
                        if (resolver != null) {
                            resolver.close();
                        }
                    }
                }
                """);

        assertResolvers(findings, 0);
    }

    @Test
    void helperThatDoesNotCloseItsArgumentIsStillALeak() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = null;
                        try {
                            resolver = factory.getServiceResourceResolver(null);
                            resolver.getResource("/content/acme");
                        } finally {
                            logIt(resolver);
                        }
                    }
                    private static void logIt(ResourceResolver resolver) {
                        System.out.println(resolver.isLive());
                    }
                }
                """);

        assertResolvers(findings, 1);
    }

    @Test
    void helperDeclaredInAnotherCompilationUnitIsNotProofAndStaysALeak() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = null;
                        try {
                            resolver = factory.getServiceResourceResolver(null);
                            resolver.getResource("/content/acme");
                        } finally {
                            Cleanup.closeQuietly(resolver);
                        }
                    }
                }
                """);

        assertResolvers(findings, 1);
    }

    @Test
    void commonsIoCloseQuietlyIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = null;
                        try {
                            resolver = factory.getServiceResourceResolver(null);
                            resolver.getResource("/content/acme");
                        } finally {
                            org.apache.commons.io.IOUtils.closeQuietly(resolver);
                        }
                    }
                }
                """);

        assertResolvers(findings, 0);
    }

    @Test
    void helperThatClosesADifferentArgumentDoesNotReleaseThisOne() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        ResourceResolver other = factory.getServiceResourceResolver(null);
                        try {
                            resolver.getResource("/content/acme");
                        } finally {
                            closeQuietly(other);
                        }
                        other.close();
                    }
                    private static void closeQuietly(ResourceResolver target) {
                        if (target != null) {
                            target.close();
                        }
                    }
                }
                """);

        assertResolvers(findings, 1);
    }

    // ── #115: an adapted session belongs to the resolver that owns it ────────────────────────────

    private long sessions(List<ResourceLeakFinding> findings) {
        return findings.stream()
                .filter(finding -> finding.kind() == ResourceLeakFinding.LeakKind.JCR_SESSION)
                .count();
    }

    @Test
    void sessionAdaptedFromAResolverClosedInFinallyIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        try {
                            Session session = resolver.adaptTo(Session.class);
                            session.getNode("/content/acme");
                        } finally {
                            resolver.close();
                        }
                    }
                }
                """);

        assertEquals(0, sessions(findings),
                () -> "Closing the owning resolver releases the adapted session: " + findings);
        assertResolvers(findings, 0);
    }

    @Test
    void sessionAdaptedFromAResolverClosedThroughAHelperIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        try {
                            Session session = resolver.adaptTo(Session.class);
                            session.getNode("/content/acme");
                        } finally {
                            closeQuietly(resolver);
                        }
                    }
                    private static void closeQuietly(ResourceResolver resolver) {
                        if (resolver != null) {
                            resolver.close();
                        }
                    }
                }
                """);

        assertEquals(0, sessions(findings),
                () -> "The helper closes the owner, so the session is released: " + findings);
    }

    @Test
    void sessionAdaptedFromATryWithResourcesResolverIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        try (ResourceResolver resolver = factory.getServiceResourceResolver(null)) {
                            Session session = resolver.adaptTo(Session.class);
                            session.getNode("/content/acme");
                        }
                    }
                }
                """);

        assertEquals(0, sessions(findings), () -> "Ownership does not depend on the spelling: " + findings);
    }

    @Test
    void sessionAdaptedFromAResolverNobodyClosesIsALeak() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        Session session = resolver.adaptTo(Session.class);
                        session.getNode("/content/acme");
                    }
                }
                """);

        assertEquals(1, sessions(findings), () -> "No close anywhere: the session is leaked: " + findings);
        assertResolvers(findings, 1);
    }

    @Test
    void sessionAdaptedFromAResolverClosedOnOnePathOnlyIsALeak() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read(boolean commit) throws Exception {
                        ResourceResolver resolver = factory.getServiceResourceResolver(null);
                        Session session = resolver.adaptTo(Session.class);
                        session.getNode("/content/acme");
                        if (commit) {
                            resolver.close();
                        }
                    }
                }
                """);

        assertEquals(1, sessions(findings),
                () -> "A resolver closed on one path does not own the session on the others: " + findings);
    }

    @Test
    void sessionAdaptedFromANullInitialisedResolverClosedInFinallyIsSilent() {
        List<ResourceLeakFinding> findings = leaks(COMPONENT + """
                    void read() throws Exception {
                        ResourceResolver resolver = null;
                        try {
                            resolver = factory.getServiceResourceResolver(null);
                            Session session = resolver.adaptTo(Session.class);
                            session.getNode("/content/acme");
                        } finally {
                            closeQuietly(resolver);
                        }
                    }
                    private static void closeQuietly(ResourceResolver resolver) {
                        if (resolver != null) {
                            resolver.close();
                        }
                    }
                }
                """);

        assertEquals(0, sessions(findings),
                () -> "The placeholder declaration does not break ownership: " + findings);
    }
}
