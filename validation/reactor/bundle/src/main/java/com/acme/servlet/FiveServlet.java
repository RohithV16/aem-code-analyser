package com.acme.servlet;
import javax.servlet.Servlet;
import org.osgi.service.component.annotations.Component;
// Sling defaults an omitted sling.servlet.methods to GET and HEAD, so this registration claims the
// same resourceType/selector/extension as FourServlet at the same ranking.
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=acme/endpoint",
        "sling.servlet.selectors=print",
        "sling.servlet.extensions=html"})
public class FiveServlet { }
