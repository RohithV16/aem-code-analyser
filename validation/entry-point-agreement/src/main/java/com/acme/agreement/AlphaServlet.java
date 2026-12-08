package com.acme.agreement;

import javax.servlet.Servlet;

import org.apache.sling.api.servlets.SlingSafeMethodsServlet;
import org.osgi.service.component.annotations.Component;

/**
 * One of two servlets claiming the same path at the same service.ranking: AEM-DUP-001, severity
 * ERROR. The committed config mutes that rule, so this finding must disappear everywhere.
 * It never has to compile — the analyser parses sources only.
 */
@Component(
        service = Servlet.class,
        property = {
                "sling.servlet.paths=/bin/agreement/duplicate",
                "sling.servlet.methods=GET"
        })
public class AlphaServlet extends SlingSafeMethodsServlet {
}
