package com.probe;

import javax.servlet.Servlet;
import org.osgi.service.component.annotations.Component;

@Component(service = Servlet.class, property = "sling.servlet.paths=/bin/probe")
class ProbeServletOne implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) { }
    public String getServletInfo() { return "probe"; }
    public void destroy() { }
}

@Component(service = Servlet.class, property = "sling.servlet.paths=/bin/probe")
class ProbeServletTwo implements Servlet {
    // Deliberately different from ProbeServletOne: AEM-DUP-010 must be demonstrated by the
    // compute() pair in ProbeComponents, not by identical servlet boilerplate.
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setContentType("text/plain");
    }
    public String getServletInfo() { return "probe-two"; }
    public void destroy() { }
}

// AEM-DUP-001, second shape: the selector lists are not equal, they only intersect. Sling serves
// 'probe/components/probe.b.html' from both, so the analyser must report the pair.
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=probe/components/probe",
        "sling.servlet.selectors={a,b}",
        "sling.servlet.extensions=html"})
class ProbeWideSelectorServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setCharacterEncoding("UTF-8");
    }
    public String getServletInfo() { return "probe-wide-selectors"; }
    public void destroy() { }
}

@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=probe/components/probe",
        "sling.servlet.selectors=b",
        "sling.servlet.extensions=html"})
class ProbeNarrowSelectorServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setBufferSize(1024);
    }
    public String getServletInfo() { return "probe-narrow-selectors"; }
    public void destroy() { }
}

// AEM-DUP-001, third shape: an omitted sling.servlet.methods is Sling's GET/HEAD default, so the
// second registration below serves GET on the same resourceType/selector/extension as the first.
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=probe/components/dup-methods",
        "sling.servlet.selectors=print",
        "sling.servlet.extensions=html",
        "sling.servlet.methods=GET"})
class ProbeExplicitGetServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setLocale(java.util.Locale.ROOT);
    }
    public String getServletInfo() { return "probe-explicit-get"; }
    public void destroy() { }
}

@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=probe/components/dup-methods",
        "sling.servlet.selectors=print",
        "sling.servlet.extensions=html"})
class ProbeOmittedMethodsServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setCharacterEncoding("ISO-8859-1");
    }
    public String getServletInfo() { return "probe-omitted-methods"; }
    public void destroy() { }
}

// AEM-DUP-001, ranking shape: the same path at rankings 10 / 0 / 10. Sling resolves a path by
// service.ranking, so only the two rank-10 servlets shadow each other; the rank-0 servlet is the
// sole claimant of its ranking and must not be reported.
@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/probe/ranked",
        "service.ranking=10"})
class ProbeRankTenFirstServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setContentType("application/json");
    }
    public String getServletInfo() { return "probe-rank-ten-first"; }
    public void destroy() { }
}

@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/probe/ranked",
        "service.ranking=0"})
class ProbeDefaultRankServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setContentType("text/csv");
    }
    public String getServletInfo() { return "probe-default-rank"; }
    public void destroy() { }
}

@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/probe/ranked",
        "service.ranking=10"})
class ProbeRankTenSecondServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setContentType("application/xml");
    }
    public String getServletInfo() { return "probe-rank-ten-second"; }
    public void destroy() { }
}
