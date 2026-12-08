// aem-analyser-disable-file AEM-QUAL-001
package com.probe;

import javax.servlet.Servlet;
import org.osgi.service.component.annotations.Component;

// Negative control for AEM-DUP-001's path pairing: one path claimed at service.ranking 10 and at the
// default 0 is a legitimate ranked override, not a duplicate. Sling resolves the path by ranking, so
// these two servlets never shadow each other and the rule must stay silent. They are registered by
// path only, which is why AEM-QUAL-001 is disabled for this control file.
@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/probe/ranked",
        "service.ranking=10"})
class ProbeRankedOverrideServlet extends org.apache.sling.api.servlets.SlingSafeMethodsServlet {
    @Override
    protected void doGet(org.apache.sling.api.SlingHttpServletRequest request,
                         org.apache.sling.api.SlingHttpServletResponse response) {
        response.setContentType("application/json");
        response.setHeader("X-Probe", "ranked-override");
    }
}

@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/probe/ranked",
        "service.ranking=0"})
class ProbeRankedDefaultServlet extends org.apache.sling.api.servlets.SlingSafeMethodsServlet {
    @Override
    protected void doPost(org.apache.sling.api.SlingHttpServletRequest request,
                          org.apache.sling.api.SlingHttpServletResponse response) {
        response.setStatus(204);
    }
}
