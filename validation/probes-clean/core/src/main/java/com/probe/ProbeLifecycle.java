package com.probe;

import java.util.Map;
import javax.jcr.Session;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.jcr.api.SlingRepository;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;

/**
 * Clean twin of the AEM-PERF-001/002 lifecycle shape: the resolver and the session are acquired in
 * {@code @Activate}, stored in a field for the life of the component, and released in
 * {@code @Deactivate}. That is the correct Declarative Services lifecycle, so neither leak rule may
 * fire here even though no {@code try}-with-resources or {@code finally} exists.
 *
 * <p>AEM-QUAL-004 does still report the resolver and session fields: field storage is what that rule
 * describes, and it is a separate concern from the release. This file is the twin for the release
 * rules only.
 *
 * <p>The fixture is source-only (as the rest of this tree is), so the factory call passes a null
 * authentication map rather than inventing a subservice that would itself need a mapping.
 */
@Component(service = Runnable.class)
class ProbeLifecycle implements Runnable {
    @Reference
    private ResourceResolverFactory factory;

    @Reference
    private SlingRepository repository;

    private ResourceResolver resolver;

    private Session session;

    @Activate
    protected void activate(Map<String, Object> properties) throws Exception {
        resolver = factory.getServiceResourceResolver(null);
        session = repository.login(new javax.jcr.SimpleCredentials("probe", "probe".toCharArray()));
    }

    @Deactivate
    protected void deactivate() throws Exception {
        if (session != null && session.isLive()) {
            session.logout();
        }
        if (resolver != null && resolver.isLive()) {
            resolver.close();
        }
    }

    public void run() { }
}
