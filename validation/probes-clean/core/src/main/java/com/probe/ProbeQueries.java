package com.probe;

import java.util.HashMap;
import java.util.Map;

import javax.jcr.query.Query;
import javax.jcr.query.QueryManager;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import com.day.cq.search.PredicateGroup;
import com.day.cq.search.QueryBuilder;

/**
 * Clean twin of the AEM-PERF-004 probe: the two documented ways of bounding a result set, neither of
 * which appears in the query literal. A rule that reports either of these over-suppresses nothing;
 * it false-positives.
 */
@Component(service = Runnable.class)
class QueryLimitsProbe implements Runnable {

    private static final String PAGE_SIZE = "25";

    @Reference
    private QueryBuilder queryBuilder;

    public void run() {
    }

    /** JCR 2.0: bounded through the query object, not the statement. */
    void setLimitBounded(QueryManager queryManager) throws Exception {
        Query q = queryManager.createQuery(
                "SELECT * FROM [cq:Page] AS p WHERE ISDESCENDANTNODE(p, '/content/probe')", Query.JCR_SQL2);
        q.setLimit(50);
        q.execute();
    }

    /** Query Builder: bounded through the predicate map, folded from a project constant. */
    void predicateBounded(javax.jcr.Session session) {
        Map<String, String> params = new HashMap<>();
        params.put("path", "/content/probe");
        params.put("type", "cq:Page");
        params.put("p.limit", PAGE_SIZE);
        queryBuilder.createQuery(PredicateGroup.create(params), session).getResult();
    }
}

/**
 * Clean twin of the constant-query and word-limit probes: the same statement shapes that really are
 * bounded — a LIMIT clause in a folded constant, and a value that mentions the word limit next to a
 * real LIMIT.
 */
@Component(service = Runnable.class)
class BoundedConstantQueryProbe implements Runnable {

    private static final String PAGE_QUERY = "SELECT * FROM [cq:Page] AS p"
            + " WHERE ISDESCENDANTNODE(p, '/content/probe') LIMIT 20";

    public void run() {
    }

    void constantWithLimit(QueryManager queryManager) throws Exception {
        queryManager.createQuery(PAGE_QUERY, Query.JCR_SQL2);
    }

    void wordLimitAndRealLimit(QueryManager queryManager) throws Exception {
        queryManager.createQuery("SELECT * FROM [cq:Page] AS p"
                + " WHERE ISDESCENDANTNODE(p, '/content/probe')"
                + " AND [dc:description] LIKE '%limit%' LIMIT 10", Query.JCR_SQL2);
    }
}
