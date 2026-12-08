package com.probe;

import java.util.HashMap;
import java.util.Map;

import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import com.day.cq.search.PredicateGroup;
import com.day.cq.search.Query;
import com.day.cq.search.QueryBuilder;

/**
 * AEM-PERF-004 probe: a Query Builder query whose params map has no {@code p.limit}. The query text
 * is not a literal at all, so this is the shape the rule could never see before it inspected the
 * predicate map. Genuinely unbounded; must be reported.
 */
@Component(service = Runnable.class)
class QueryBuilderProbe implements Runnable {

    @Reference
    private QueryBuilder queryBuilder;

    public void run() {
        Map<String, String> params = new HashMap<>();
        params.put("path", "/content/probe");
        params.put("type", "cq:Page");
        Query query = queryBuilder.createQuery(PredicateGroup.create(params), null);
        query.getResult();
    }
}

/**
 * AEM-PERF-004 probe: the query text lives in a constant, and a full-text value merely mentions the
 * word "limit". Neither is a result bound, so both must be reported (and the constants are also the
 * shape the parser could not read at all before).
 */
@Component(service = Runnable.class)
class ConstantQueryProbe implements Runnable {

    private static final String ASSET_QUERY =
            "SELECT * FROM [dam:Asset] AS a WHERE ISDESCENDANTNODE(a, '/content/probe')";

    @Reference
    private QueryBuilder queryBuilder;

    public void run() {
    }

    void constant(javax.jcr.query.QueryManager queryManager) throws Exception {
        queryManager.createQuery(ASSET_QUERY, "JCR-SQL2");
    }

    void wordLimit(javax.jcr.query.QueryManager queryManager) throws Exception {
        queryManager.createQuery("SELECT * FROM [dam:Asset] AS a"
                + " WHERE ISDESCENDANTNODE(a, '/content/probe') AND [dc:description] LIKE '%limit%'",
                "JCR-SQL2");
    }
}

/**
 * AEM-PERF-001 probe: the resolver is closed, but only after an early return, so one path leaks it.
 */
@Component(service = Runnable.class)
class EarlyReturnLeakProbe implements Runnable {

    @Reference
    private ResourceResolverFactory factory;

    public void run() {
    }

    String read(String path) throws Exception {
        ResourceResolver resolver = factory.getServiceResourceResolver(
                Map.of(ResourceResolverFactory.SUBSERVICE, "probe-leak"));
        var resource = resolver.getResource(path);
        if (resource == null) {
            return null;
        }
        resolver.close();
        return resource.getName();
    }
}
