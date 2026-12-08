package com.acme.agreement;

import javax.servlet.Servlet;

import org.apache.sling.api.servlets.SlingSafeMethodsServlet;
import org.osgi.service.component.annotations.Component;

/** The second claimant of {@link AlphaServlet}'s path: the other half of AEM-DUP-001. */
@Component(
        service = Servlet.class,
        property = {
                "sling.servlet.paths=/bin/agreement/duplicate",
                "sling.servlet.methods=GET"
        })
public class BetaServlet extends SlingSafeMethodsServlet {
}
