package com.probe;

import javax.servlet.Servlet;
import org.osgi.service.component.annotations.Component;

@Component(service = Servlet.class,
        property = {"sling.servlet.resourceTypes=probe/components/probe",
                "sling.servlet.extensions=html"})
class ProbeServletOne implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) { }
    public String getServletInfo() { return "probe"; }
    public void destroy() { }
}

@Component(service = Servlet.class,
        property = {"sling.servlet.resourceTypes=probe/components/classic",
                "sling.servlet.extensions=json"})
class ProbeServletTwo implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setContentType("text/plain");
    }
    public String getServletInfo() { return "probe-two"; }
    public void destroy() { }
}

// Clean twin of the intersecting-selector probe: the same overlapping tuples, but service.ranking
// differs (10 vs Sling's default 0), so the higher ranking resolves the shadowing and the pair must
// stay silent. The class above also proves that an omitted selector list is the default entry and
// does not collide with a named selector.
@Component(service = Servlet.class,
        property = {"sling.servlet.resourceTypes=probe/components/probe",
                "sling.servlet.selectors={a,b}",
                "sling.servlet.extensions=html",
                "service.ranking=10"})
class ProbeRankedWideSelectorServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setCharacterEncoding("UTF-8");
    }
    public String getServletInfo() { return "probe-ranked-wide-selectors"; }
    public void destroy() { }
}

@Component(service = Servlet.class,
        property = {"sling.servlet.resourceTypes=probe/components/probe",
                "sling.servlet.selectors=b",
                "sling.servlet.extensions=html"})
class ProbeRankedNarrowSelectorServlet implements Servlet {
    public void init(javax.servlet.ServletConfig config) { }
    public javax.servlet.ServletConfig getServletConfig() { return null; }
    public void service(javax.servlet.ServletRequest req, javax.servlet.ServletResponse res) {
        res.setBufferSize(1024);
    }
    public String getServletInfo() { return "probe-ranked-narrow-selectors"; }
    public void destroy() { }
}

// Clean twin of the omitted-methods probe: extending SlingAllMethodsServlet changes nothing about the
// registration. Sling takes the methods default "regardless of which methods are actually
// implemented/handled by the servlet", so this POST-only registration and the GET/HEAD default below
// share no method and must stay silent.
@Component(service = Servlet.class,
        property = {"sling.servlet.resourceTypes=probe/components/dup-methods",
                "sling.servlet.selectors=print",
                "sling.servlet.extensions=html",
                "sling.servlet.methods=POST"})
class ProbePostOnlyAllMethodsServlet extends org.apache.sling.api.servlets.SlingAllMethodsServlet {
    @Override
    protected void doPost(org.apache.sling.api.SlingHttpServletRequest request,
                          org.apache.sling.api.SlingHttpServletResponse response) {
        response.setStatus(201);
    }
}

@Component(service = Servlet.class,
        property = {"sling.servlet.resourceTypes=probe/components/dup-methods",
                "sling.servlet.selectors=print",
                "sling.servlet.extensions=html"})
class ProbeDefaultMethodsServlet extends org.apache.sling.api.servlets.SlingSafeMethodsServlet {
    @Override
    protected void doGet(org.apache.sling.api.SlingHttpServletRequest request,
                         org.apache.sling.api.SlingHttpServletResponse response) {
        response.setStatus(200);
    }
}
