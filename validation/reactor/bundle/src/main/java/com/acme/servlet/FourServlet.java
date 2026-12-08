package com.acme.servlet;
import javax.servlet.Servlet;
import org.osgi.service.component.annotations.Component;
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=acme/endpoint",
        "sling.servlet.selectors=print",
        "sling.servlet.extensions=html",
        "sling.servlet.methods=GET"})
public class FourServlet { }
