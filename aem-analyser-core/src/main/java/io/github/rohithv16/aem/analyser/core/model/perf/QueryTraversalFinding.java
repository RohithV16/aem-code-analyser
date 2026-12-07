package io.github.rohithv16.aem.analyser.core.model.perf;

import java.nio.file.Path;

/**
 * Finding representing a risky unconstrained JCR/Oak repository query.
 *
 * @param queryString   the query literal for a JCR/Oak {@code createQuery}/{@code findResources} call;
 *                      empty for a Query Builder site, whose predicates are a map rather than a string
 * @param queryLanguage the literal language argument, or {@link #QUERY_BUILDER} for a Query Builder call
 * @param bounded       whether the call site itself proves a result limit — a {@code LIMIT}/{@code
 *                      maxResults} clause in the literal, a {@code setLimit(n)} on the query variable, or
 *                      a {@code p.limit} predicate in the Query Builder params. Recorded by the parser,
 *                      which is the only place that can see the surrounding statements.
 */
public record QueryTraversalFinding(
        Path filePath,
        int line,
        int column,
        String queryString,
        String queryLanguage,
        boolean bounded
) {

    /** {@code queryLanguage} of a {@code QueryBuilder.createQuery(PredicateGroup, Session)} site. */
    public static final String QUERY_BUILDER = "QueryBuilder";

    public boolean isQueryBuilder() {
        return QUERY_BUILDER.equals(queryLanguage);
    }
}
