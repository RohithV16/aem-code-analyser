package com.probe;

import java.util.HashMap;
import java.util.Map;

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
