package io.github.rohithv16.aem.analyser.core.parser.java.visitor;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.stmt.TryStmt;
import io.github.rohithv16.aem.analyser.core.model.perf.QueryTraversalFinding;
import io.github.rohithv16.aem.analyser.core.model.perf.ResourceLeakFinding;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * AST visitor detecting unclosed ResourceResolvers, unclosed JCR Sessions,
 * and high-risk Oak query repository traversal patterns.
 */
public final class ResourceLeakVisitor {

    private static final Set<String> RESOLVER_FACTORY_METHODS = Set.of(
            "getServiceResourceResolver",
            "getResourceResolver",
            "getAdministrativeResourceResolver"
    );

    /** Methods that release a resolver or session. */
    private static final Set<String> RESOLVER_CLOSE_METHODS = Set.of("close");
    private static final Set<String> SESSION_CLOSE_METHODS = Set.of("close", "logout");

    /**
     * DS lifecycle annotations. A field acquired under one of the activation annotations is owned by
     * the component, so the matching {@code @Deactivate} is the only place that can release it.
     * Simple names, because the annotation may be imported or written fully qualified.
     */
    private static final Set<String> ACTIVATION_ANNOTATIONS = Set.of("Activate", "Modified");
    private static final String DEACTIVATE_ANNOTATION = "Deactivate";

    private static final Set<String> SESSION_LOGIN_METHODS = Set.of(
            "loginService",
            "loginAdministrative",
            "login",
            "loginByToken",
            "impersonate"
    );

    public record LeakAnalysisResult(
            List<ResourceLeakFinding> leakFindings,
            List<QueryTraversalFinding> traversalFindings
    ) {}

    public LeakAnalysisResult analyze(CompilationUnit cu, Path filePath) {
        List<ResourceLeakFinding> leaks = new ArrayList<>();
        List<QueryTraversalFinding> traversals = new ArrayList<>();
        Set<String> factoryReceivers = collectReceivers(cu, "ResourceResolverFactory");
        Set<String> repositoryReceivers = collectReceivers(cu, "Repository");

        for (MethodCallExpr call : cu.findAll(MethodCallExpr.class)) {
            String name = call.getNameAsString();

            // 1. ResourceResolver Factory call (only calls made through a factory, never borrowed
            //    resolvers such as asset.getResourceResolver())
            if (isResourceResolverFactoryCall(call, name, factoryReceivers)) {
                if (!isInsideTryWithResources(call) && !isDirectlyReturned(call)) {
                    String varName = findAssignedVariableName(call);
                    Node enclosingScope = findEnclosingScope(call);
                    if (varName == null || enclosingScope == null
                            || (!isReleased(call, varName, RESOLVER_CLOSE_METHODS)
                                    && !isReturnedFromMethod(enclosingScope, varName))) {
                        int line = call.getRange().map(r -> r.begin.line).orElse(1);
                        int col = call.getRange().map(r -> r.begin.column).orElse(1);
                        leaks.add(new ResourceLeakFinding(
                                filePath, line, col, varName, name, ResourceLeakFinding.LeakKind.RESOURCE_RESOLVER
                        ));
                    }
                }
            }

            // 2. JCR Session login call
            if (SESSION_LOGIN_METHODS.contains(name) && isLoginReceiver(call, name, repositoryReceivers)) {
                if (!isInsideTryWithResources(call) && !isDirectlyReturned(call)) {
                    String varName = findAssignedVariableName(call);
                    Node enclosingScope = findEnclosingScope(call);
                    if (varName == null || enclosingScope == null
                            || (!isReleased(call, varName, SESSION_CLOSE_METHODS)
                                    && !isReturnedFromMethod(enclosingScope, varName))) {
                        int line = call.getRange().map(r -> r.begin.line).orElse(1);
                        int col = call.getRange().map(r -> r.begin.column).orElse(1);
                        leaks.add(new ResourceLeakFinding(
                                filePath, line, col, varName, name, ResourceLeakFinding.LeakKind.JCR_SESSION
                        ));
                    }
                }
            }

            // 3. adaptTo(Session.class)
            if (name.equals("adaptTo") && call.getArguments().size() == 1) {
                Expression arg = call.getArgument(0);
                if (arg instanceof ClassExpr classExpr) {
                    String adaptedType = classExpr.getType().asString();
                    boolean sessionType = adaptedType.equals("Session") || adaptedType.endsWith(".Session");
                    if (sessionType) {
                    if (!isInsideTryWithResources(call) && !isDirectlyReturned(call)
                            && !isScopeManagedByTryWithResources(call)
                            && !isBorrowedReceiver(call, factoryReceivers)
                            && !isReceiverReleased(call, factoryReceivers)) {
                        String varName = findAssignedVariableName(call);
                        Node enclosingScope = findEnclosingScope(call);
                        if (varName == null || enclosingScope == null
                                || (!isReleased(call, varName, SESSION_CLOSE_METHODS)
                                        && !isReturnedFromMethod(enclosingScope, varName))) {
                            int line = call.getRange().map(r -> r.begin.line).orElse(1);
                            int col = call.getRange().map(r -> r.begin.column).orElse(1);
                            leaks.add(new ResourceLeakFinding(
                                    filePath, line, col, varName, "adaptTo(Session.class)", ResourceLeakFinding.LeakKind.JCR_SESSION
                            ));
                        }
                    }
                }
                }
            }

            // 4. Query risks: record every literal findResources(query, lang) / createQuery(query, lang)
            //    call site AND every Query Builder createQuery(PredicateGroup, Session) site. AEM-PERF-003
            //    (unbounded traversal) and AEM-PERF-004 (no result limit) each apply their own predicate;
            //    filtering here made PERF-004 blind to bounded-risk queries and forced it into a raw line
            //    scan that matched comments and log strings. Boundedness is decided here, where the
            //    surrounding statements (setLimit, params.put) are still visible.
            if (name.equals("findResources") || name.equals("createQuery")) {
                recordQueryCalls(call, filePath, traversals);
            }
        }

        return new LeakAnalysisResult(leaks, traversals);
    }

    // ── Query boundedness ───────────────────────────────────────────────────────────────────────
    //
    // AEM-PERF-004 asks "is this result set bounded?". The literal alone cannot answer that: the JCR
    // 2.0 API bounds a query with Query.setLimit(n) after createQuery, and the Query Builder takes a
    // predicate map whose p.limit is set on a different statement. Both forms are local to the method
    // that creates the query, so the parser records the verdict while it still has the AST and the
    // rule stays a pure predicate over the recorded facts.

    /** Query Builder predicate key that bounds a result set. */
    private static final String LIMIT_KEY = "p.limit";

    private void recordQueryCalls(MethodCallExpr call, Path filePath,
                                  List<QueryTraversalFinding> traversals) {
        if (call.getArguments().isEmpty()) {
            return;
        }
        int line = call.getRange().map(r -> r.begin.line).orElse(1);
        int col = call.getRange().map(r -> r.begin.column).orElse(1);
        Expression first = call.getArgument(0);

        // The query text need not be inline: a static final constant or a local String variable is the
        // idiomatic form for a statement longer than a screen line, and it is still the query. Fold
        // what this file can read; anything else (a method call, a request parameter) records nothing.
        String query = stringValue(first);
        if (query != null) {
            String lang = call.getArguments().size() > 1 ? stringValue(call.getArgument(1)) : null;
            boolean bounded = hasLiteralLimit(query) || hasSetLimitCall(call);
            traversals.add(new QueryTraversalFinding(filePath, line, col, query,
                    lang != null ? lang : "JCR-SQL2", bounded));
            return;
        }

        // queryBuilder.createQuery(PredicateGroup.create(params), session): no literal to inspect, so
        // the predicate map is the whole evidence. Unknown map (a helper method, a parameter) records
        // nothing — an opaque map is not proof of an unbounded query.
        Expression params = predicateParams(first);
        if (params != null) {
            Boolean bounded = paramsBounded(params, call);
            if (bounded != null) {
                traversals.add(new QueryTraversalFinding(filePath, line, col, "",
                        QueryTraversalFinding.QUERY_BUILDER, bounded));
            }
        }
    }

    /**
     * The compile-time text a query argument folds to, or {@code null} when this file cannot read it.
     * Folds a literal, a text block, a {@code +} concatenation of those, and a name that resolves to a
     * local variable or a {@code final} field whose initializer folds the same way. A reassigned local,
     * a method call or a request parameter does not fold: guessing there would invent a query.
     */
    private String stringValue(Expression expression) {
        return stringValue(expression, new HashSet<>());
    }

    private String stringValue(Expression expression, Set<String> seen) {
        if (expression instanceof StringLiteralExpr literal) {
            return literal.getValue();
        }
        if (expression instanceof com.github.javaparser.ast.expr.TextBlockLiteralExpr block) {
            return block.getValue();
        }
        if (expression instanceof com.github.javaparser.ast.expr.EnclosedExpr enclosed) {
            return stringValue(enclosed.getInner(), seen);
        }
        if (expression instanceof com.github.javaparser.ast.expr.BinaryExpr binary
                && binary.getOperator() == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS) {
            String left = stringValue(binary.getLeft(), seen);
            String right = stringValue(binary.getRight(), seen);
            return left != null && right != null ? left + right : null;
        }
        boolean qualified = expression instanceof com.github.javaparser.ast.expr.FieldAccessExpr;
        String name;
        if (expression instanceof com.github.javaparser.ast.expr.NameExpr nameExpr) {
            name = nameExpr.getNameAsString();
        } else if (expression instanceof com.github.javaparser.ast.expr.FieldAccessExpr fieldAccess) {
            name = fieldAccess.getNameAsString();
        } else {
            return null;
        }
        if (!seen.add(name)) {
            return null;
        }
        for (VariableDeclarator declarator : stringDeclarators(name, !qualified, expression)) {
            String value = declarator.getInitializer()
                    .map(initializer -> stringValue(initializer, seen))
                    .orElse(null);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /**
     * Declarators that may hold the named string: a local in the enclosing method for a bare name, a
     * {@code final} or {@code static} field for a qualified one.
     */
    private List<VariableDeclarator> stringDeclarators(String name, boolean locals, Node context) {
        List<VariableDeclarator> declarators = new ArrayList<>();
        MethodDeclaration method = findEnclosingMethod(context);
        if (locals && method != null && !isReassigned(name, method)) {
            method.findAll(VariableDeclarator.class).stream()
                    .filter(declarator -> declarator.getNameAsString().equals(name))
                    .filter(declarator -> declarator.getInitializer().isPresent())
                    .forEach(declarators::add);
        }
        context.findCompilationUnit().ifPresent(cu -> cu.findAll(VariableDeclarator.class).stream()
                .filter(declarator -> declarator.getNameAsString().equals(name))
                .filter(declarator -> declarator.getInitializer().isPresent())
                .filter(declarator -> declarator.findAncestor(
                                com.github.javaparser.ast.body.FieldDeclaration.class)
                        .map(field -> field.isFinal() || field.isStatic())
                        .orElse(false))
                .forEach(declarators::add));
        return declarators;
    }

    /** True when the method assigns the name after its declaration, so its initializer is not the value. */
    private static boolean isReassigned(String name, MethodDeclaration method) {
        return method.findAll(com.github.javaparser.ast.expr.AssignExpr.class).stream()
                .anyMatch(assign -> assign.getTarget().toString().equals(name));
    }

    /**
     * The {@code LIMIT} / {@code maxResults} clause, matched as a clause rather than as a word.
     *
     * <p>A statement is bounded when it carries a real limit clause — {@code LIMIT 50},
     * {@code LIMIT $n} (JCR-SQL2) or {@code maxResults …} (XPath). Quoted values and bracketed
     * property/nodetype names are stripped first, so {@code LIKE '%limit%'} and
     * {@code [acme:RateLimit]} are not read as clauses: they mention the word, they do not limit the
     * result set.
     */
    private static boolean hasLiteralLimit(String query) {
        String stripped = stripLiteralRegions(query);
        return LIMIT_CLAUSE.matcher(stripped).find() || MAX_RESULTS_CLAUSE.matcher(stripped).find();
    }

    /** JCR-SQL2 {@code LIMIT <n>} / {@code LIMIT $bind}. */
    private static final java.util.regex.Pattern LIMIT_CLAUSE =
            java.util.regex.Pattern.compile("(?i)\\blimit\\s+(\\d+|\\$)");

    /** XPath {@code (maxResults <n>)} option. */
    private static final java.util.regex.Pattern MAX_RESULTS_CLAUSE =
            java.util.regex.Pattern.compile("(?i)\\bmaxresults\\b");

    /**
     * Blanks the contents of quoted string literals ({@code '…'}, with {@code ''} escapes) and of
     * bracketed names ({@code [ … ]}), keeping the statement's clause words intact.
     */
    private static String stripLiteralRegions(String query) {
        StringBuilder out = new StringBuilder(query.length());
        boolean inString = false;
        boolean inBracket = false;
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if (inString) {
                if (c == '\'') {
                    if (i + 1 < query.length() && query.charAt(i + 1) == '\'') {
                        i++; // '' is an escaped quote inside the literal
                        continue;
                    }
                    inString = false;
                    out.append('\'');
                }
                continue;
            }
            if (inBracket) {
                if (c == ']') {
                    inBracket = false;
                }
                continue;
            }
            if (c == '\'') {
                inString = true;
                out.append('\'');
                continue;
            }
            if (c == '[') {
                inBracket = true;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * {@code Query.setLimit(n)} in either documented form: chained onto the creating call
     * ({@code createQuery(sql, lang).setLimit(50)}) or on the variable it was assigned to.
     *
     * <p>The limit is tied to the query object, not to the name: an assigned {@code setLimit} counts
     * only when it sits in the same block as the {@code createQuery} that binds that name, after it,
     * and before any reassignment of the name. A same-named {@code Query} in a sibling branch, or the
     * previous object a reused name pointed at, therefore cannot bound this query. Only a positive,
     * resolvable value counts; {@code setLimit(0)} removes the limit per the JCR spec, and a value
     * this file cannot resolve is not proof.
     */
    private boolean hasSetLimitCall(MethodCallExpr createQuery) {
        Node current = createQuery;
        while (current.getParentNode().orElse(null) instanceof MethodCallExpr parent) {
            Node chainedFrom = current;
            if (parent.getNameAsString().equals("setLimit") && parent.getArguments().size() == 1
                    && parent.getScope().map(scope -> scope == chainedFrom || scope.isAncestorOf(createQuery)).orElse(false)
                    && isPositiveLimit(parent.getArgument(0))) {
                return true;
            }
            current = parent;
        }
        String variable = findAssignedVariableName(createQuery);
        Node binding = findBinding(createQuery);
        if (variable == null || binding == null) {
            return false;
        }
        com.github.javaparser.ast.stmt.BlockStmt block =
                binding.findAncestor(com.github.javaparser.ast.stmt.BlockStmt.class).orElse(null);
        if (block == null) {
            return false;
        }
        for (MethodCallExpr call : block.findAll(MethodCallExpr.class)) {
            if (!call.getNameAsString().equals("setLimit") || call.getArguments().size() != 1
                    || !isPositiveLimit(call.getArgument(0))) {
                continue;
            }
            if (!call.getScope().map(scopeExpr -> scopeExpr.toString().equals(variable)).orElse(false)) {
                continue;
            }
            // Same block as the binding: a limit inside a branch of it is not a guarantee either.
            if (!call.findAncestor(com.github.javaparser.ast.stmt.BlockStmt.class).map(block::equals).orElse(false)) {
                continue;
            }
            if (!isAfter(call, createQuery)) {
                continue; // set before this query existed: it belongs to a previous object
            }
            if (isReassignedBetween(variable, createQuery, call, binding)) {
                continue; // the name pointed at another Query by the time this limit was set
            }
            return true;
        }
        return false;
    }

    /** The declarator or assignment that binds this call's result to a variable. */
    private static Node findBinding(Node node) {
        Node current = node;
        while (current != null) {
            if (current instanceof VariableDeclarator || current instanceof com.github.javaparser.ast.expr.AssignExpr) {
                return current;
            }
            current = current.getParentNode().orElse(null);
        }
        return null;
    }

    /** True when {@code later} starts after {@code earlier} in the source. */
    private static boolean isAfter(Node later, Node earlier) {
        long laterPosition = position(later);
        return laterPosition >= 0 && laterPosition > position(earlier);
    }

    private static long position(Node node) {
        return node.getRange().map(range -> ((long) range.begin.line << 20) | range.begin.column).orElse(-1L);
    }

    /** True when the name is assigned to a different object between these two nodes. */
    private static boolean isReassignedBetween(String name, Node from, Node to, Node binding) {
        List<com.github.javaparser.ast.expr.AssignExpr> assignments = binding
                .findAncestor(com.github.javaparser.ast.stmt.BlockStmt.class)
                .map(block -> block.findAll(com.github.javaparser.ast.expr.AssignExpr.class))
                .orElse(List.of());
        return assignments.stream()
                .filter(assign -> assign != binding)
                .filter(assign -> assign.getTarget().toString().equals(name))
                .anyMatch(assign -> isAfter(assign, from) && !isAfter(assign, to));
    }

    /** True when the expression folds to an integer greater than zero. */
    private static boolean isPositiveLimit(Expression value) {
        Integer limit = resolveInt(value);
        return limit != null && limit > 0;
    }

    /** Integer literal, or a {@code static final int}/{@code final int} constant naming one. */
    private static Integer resolveInt(Expression value) {
        Integer literal = parseInt(AnnotationUtils.expressionToString(value));
        if (literal != null) {
            return literal;
        }
        if (!(value instanceof com.github.javaparser.ast.expr.NameExpr name)) {
            return null;
        }
        return value.findCompilationUnit()
                .flatMap(cu -> cu.findAll(VariableDeclarator.class).stream()
                        .filter(declarator -> declarator.getNameAsString().equals(name.getNameAsString()))
                        .flatMap(declarator -> declarator.getInitializer().stream())
                        .map(AnnotationUtils::expressionToString)
                        .map(ResourceLeakVisitor::parseInt)
                        .filter(java.util.Objects::nonNull)
                        .findFirst())
                .orElse(null);
    }

    private static Integer parseInt(String text) {
        if (text == null) {
            return null;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * The predicate map of a {@code QueryBuilder.createQuery(PredicateGroup, Session)} call, or null
     * when the first argument is not a {@code PredicateGroup}. Handles the inline
     * {@code PredicateGroup.create(map)} form and a {@code PredicateGroup} variable initialized with it.
     */
    private Expression predicateParams(Expression first) {
        if (first instanceof MethodCallExpr create && isPredicateGroupCreate(create)) {
            return create.getArgument(0);
        }
        if (first instanceof com.github.javaparser.ast.expr.NameExpr name) {
            VariableDeclarator declarator = findDeclarator(name.getNameAsString(), first);
            if (declarator == null || !declarator.getType().asString().contains("PredicateGroup")) {
                return null;
            }
            return declarator.getInitializer()
                    .filter(init -> init instanceof MethodCallExpr create && isPredicateGroupCreate(create))
                    .map(init -> init.asMethodCallExpr().getArgument(0))
                    .orElse(null);
        }
        return null;
    }

    private static boolean isPredicateGroupCreate(MethodCallExpr call) {
        return call.getNameAsString().equals("create")
                && call.getArguments().size() == 1
                && call.getScope().map(scope -> scope.toString().contains("PredicateGroup")).orElse(false);
    }

    /**
     * Whether the Query Builder params prove a limit: a {@code p.limit} key in the map literal, or a
     * {@code put("p.limit", …)} on the local map variable.
     *
     * @return {@code TRUE} when a {@code p.limit} with an enabling value was read; {@code FALSE} when
     *         every part of the map was read and none set one; {@code null} when part of the map is
     *         opaque here (built by a helper method, a method parameter, a field this file cannot
     *         see), which the caller records as "unknown" rather than as a verdict. Reading a
     *         {@code new HashMap<>()} plus every {@code put} on it reads the whole map; a call to a
     *         method that returns one does not, so "no p.limit found" there is not evidence.
     */
    private Boolean paramsBounded(Expression params, MethodCallExpr site) {
        List<Expression> sources = new ArrayList<>();
        String mapVariable = null;
        if (params instanceof com.github.javaparser.ast.expr.NameExpr name) {
            VariableDeclarator declarator = findDeclarator(name.getNameAsString(), site);
            if (declarator == null) {
                return null;
            }
            mapVariable = name.getNameAsString();
            declarator.getInitializer().ifPresent(sources::add);
        } else if (params instanceof MethodCallExpr || params instanceof com.github.javaparser.ast.expr.ObjectCreationExpr) {
            sources.add(params);
        } else {
            return null;
        }
        if (sources.isEmpty()) {
            return null; // declared without an initializer: nothing in this file says what it holds
        }
        Node method = findEnclosingMethod(site);
        if (mapVariable != null && method != null) {
            String variable = mapVariable;
            method.findAll(MethodCallExpr.class).stream()
                    .filter(call -> call.getNameAsString().equals("put") && call.getArguments().size() >= 2)
                    .filter(call -> call.getScope().map(scope -> scope.toString().equals(variable)).orElse(false))
                    .forEach(sources::add);
        }
        boolean readWholeMap = true;
        for (Expression source : sources) {
            Boolean limit = limitSetting(source);
            if (Boolean.TRUE.equals(limit)) {
                return true;
            }
            if (limit == null) {
                readWholeMap = false;
            }
        }
        return readWholeMap ? Boolean.FALSE : null;
    }

    /**
     * What one params-map expression says about {@code p.limit}. {@code put(key, value)},
     * {@code Map.of(k, v, …)} and an empty map container are read: {@code TRUE} for an enabling
     * {@code p.limit}, {@code FALSE} for a map that was read and does not set one ({@code p.limit = -1}
     * is Query Builder's "no limit"). {@code null} for anything this method cannot read — notably a
     * helper call that builds the map.
     */
    private static Boolean limitSetting(Expression source) {
        if (source instanceof com.github.javaparser.ast.expr.ObjectCreationExpr) {
            return Boolean.FALSE; // new HashMap<>(): an empty map, no limit in it
        }
        if (!(source instanceof MethodCallExpr call)) {
            return null;
        }
        if (call.getNameAsString().equals("put") && call.getArguments().size() >= 2) {
            if (!isLimitKey(call.getArgument(0))) {
                return Boolean.FALSE;
            }
            return !isDisabledLimit(call.getArgument(1));
        }
        if (call.getNameAsString().equals("of")) {
            for (int i = 0; i + 1 < call.getArguments().size(); i += 2) {
                if (isLimitKey(call.getArgument(i))) {
                    return !isDisabledLimit(call.getArgument(i + 1));
                }
            }
            return Boolean.FALSE;
        }
        return null;
    }

    /** {@code "p.limit"} literally, or the {@code PredicateGroup.PARAM_LIMIT} constant naming it. */
    private static boolean isLimitKey(Expression key) {
        String text = AnnotationUtils.expressionToString(key);
        if (text == null) {
            return false;
        }
        String folded = text.trim();
        return folded.equals(LIMIT_KEY) || folded.endsWith("PARAM_LIMIT");
    }

    private static boolean isDisabledLimit(Expression value) {
        String text = AnnotationUtils.expressionToString(value);
        return text != null && text.trim().equals("-1");
    }

    /** A variable declarator with an initializer, in the enclosing method first, then the file. */
    private VariableDeclarator findDeclarator(String name, Node context) {
        MethodDeclaration method = findEnclosingMethod(context);
        Node scope = method != null ? method : context.findCompilationUnit().orElse(null);
        if (scope == null) {
            return null;
        }
        for (VariableDeclarator declarator : scope.findAll(VariableDeclarator.class)) {
            if (declarator.getNameAsString().equals(name) && declarator.getInitializer().isPresent()) {
                return declarator;
            }
        }
        return null;
    }

    private boolean isInsideTryWithResources(Node node) {
        Node current = node;
        while (current != null) {
            Node parent = current.getParentNode().orElse(null);
            if (parent instanceof TryStmt tryStmt) {
                for (Expression res : tryStmt.getResources()) {
                    if (res == current || res.isAncestorOf(node)) {
                        return true;
                    }
                }
            }
            current = parent;
        }
        return false;
    }

    /**
     * True when the receiver of this call is itself a try-with-resources resource, e.g.
     * {@code try (ResourceResolver resolver = ...) { resolver.adaptTo(Session.class); }}.
     * Closing the resolver releases the adapted session, so this is not a leak.
     */
    private boolean isScopeManagedByTryWithResources(MethodCallExpr call) {
        String scope = call.getScope().map(Expression::toString).orElse("");
        if (scope.isBlank()) {
            return false;
        }
        Node current = call;
        while (current != null) {
            Node parent = current.getParentNode().orElse(null);
            if (parent instanceof TryStmt tryStmt) {
                for (Expression resource : tryStmt.getResources()) {
                    String text = resource.toString();
                    if (text.contains(scope + " =") || text.contains(scope + "=")
                            || text.startsWith(scope + " ") || text.equals(scope)
                            || resource.isAncestorOf(call)) {
                        return true;
                    }
                }
            }
            current = parent;
        }
        return false;
    }

    /**
     * True when the adapted receiver is not owned by this method: a parameter or a field. Closing a
     * session adapted from a caller-owned resolver would be wrong, and closing the resolver releases
     * the session anyway.
     */
    private boolean isBorrowedReceiver(MethodCallExpr call, Set<String> factoryReceivers) {
        String scope = call.getScope().map(Expression::toString).orElse("");
        if (scope.isBlank()) {
            return false;
        }
        MethodDeclaration method = findEnclosingMethod(call);
        if (method == null) {
            return false;
        }
        for (com.github.javaparser.ast.body.Parameter parameter : method.getParameters()) {
            if (parameter.getNameAsString().equals(scope)) {
                return true;
            }
        }
        for (VariableDeclarator variable : method.findAll(VariableDeclarator.class)) {
            if (variable.getNameAsString().equals(scope) && variable.getInitializer().isPresent()) {
                Expression initializer = variable.getInitializer().get();
                if (initializer.isMethodCallExpr()) {
                    MethodCallExpr acquisition = initializer.asMethodCallExpr();
                    // Only a factory acquisition transfers ownership; request/resource/asset
                    // resolvers are borrowed and must not have their session closed.
                    return !isResourceResolverFactoryCall(acquisition, acquisition.getNameAsString(), factoryReceivers);
                }
                return false;
            }
        }
        return !method.findAll(VariableDeclarator.class).stream()
                .anyMatch(variable -> variable.getNameAsString().equals(scope)); // field/outer scope
    }

    private MethodDeclaration findEnclosingMethod(Node call) {
        Node current = call.getParentNode().orElse(null);
        while (current != null) {
            if (current instanceof MethodDeclaration method) {
                return method;
            }
            current = current.getParentNode().orElse(null);
        }
        return null;
    }

    /**
     * Distinguishes a resolver acquired from a {@code ResourceResolverFactory} from a borrowed
     * resolver such as {@code asset.getResourceResolver()}. Only the former must be closed.
     */
    private boolean isResourceResolverFactoryCall(MethodCallExpr call, String name,
                                                  Set<String> factoryReceivers) {
        if (!RESOLVER_FACTORY_METHODS.contains(name)) {
            return false;
        }
        if (name.equals("getServiceResourceResolver") || name.equals("getAdministrativeResourceResolver")) {
            return true;
        }
        String scopeText = call.getScope().map(Expression::toString).orElse("");
        String simpleScope = call.getScope().filter(Expression::isNameExpr)
                .map(expression -> expression.asNameExpr().getNameAsString())
                .orElse(scopeText);
        String lower = scopeText.toLowerCase(Locale.ROOT);
        return factoryReceivers.contains(simpleScope)
                || lower.contains("factory")
                || lower.contains("repository");
    }

    private boolean isLoginReceiver(MethodCallExpr call, String name, Set<String> repositoryReceivers) {
        if (!name.equals("login") && !name.equals("loginByToken")) {
            return true; // loginService/loginAdministrative/impersonate are unambiguous APIs
        }
        String scopeText = call.getScope().map(Expression::toString).orElse("");
        String simpleScope = call.getScope().filter(Expression::isNameExpr)
                .map(expression -> expression.asNameExpr().getNameAsString())
                .orElse(scopeText);
        return repositoryReceivers.contains(simpleScope)
                || scopeText.toLowerCase(Locale.ROOT).contains("repository");
    }

    private Set<String> collectReceivers(CompilationUnit cu, String typeSuffix) {
        Set<String> names = new HashSet<>();
        for (com.github.javaparser.ast.body.FieldDeclaration field : cu.findAll(com.github.javaparser.ast.body.FieldDeclaration.class)) {
            if (field.getElementType().asString().contains(typeSuffix)) {
                field.getVariables().forEach(variable -> names.add(variable.getNameAsString()));
            }
        }
        for (com.github.javaparser.ast.body.Parameter parameter : cu.findAll(com.github.javaparser.ast.body.Parameter.class)) {
            if (parameter.getType().asString().contains(typeSuffix)) {
                names.add(parameter.getNameAsString());
            }
        }
        for (VariableDeclarator variable : cu.findAll(VariableDeclarator.class)) {
            if (variable.getType().asString().contains(typeSuffix)) {
                names.add(variable.getNameAsString());
            }
        }
        return names;
    }

    private String findAssignedVariableName(MethodCallExpr call) {
        Node current = call;
        while (current != null) {
            if (current instanceof VariableDeclarator vd) {
                return vd.getNameAsString();
            }
            if (current instanceof com.github.javaparser.ast.expr.AssignExpr assignExpr) {
                return assignExpr.getTarget().toString();
            }
            current = current.getParentNode().orElse(null);
        }
        return null;
    }

    private Node findEnclosingScope(Node node) {
        Node current = node;
        while (current != null) {
            if (current instanceof MethodDeclaration md) {
                return md;
            }
            current = current.getParentNode().orElse(null);
        }
        return null;
    }

    /**
     * True when every path from this acquisition to the method's exit releases the object.
     *
     * <p>A close anywhere in the method is not enough: it has to be reached from the acquisition and
     * it has to run when the work in between throws or returns early. Two shapes qualify:
     * <ol>
     *   <li>a {@code close}/{@code logout} (or a same-file helper that closes its argument, e.g.
     *       {@code closeQuietly(rr)}) in the {@code finally} of a {@code try} around the acquisition or
     *       directly after it;</li>
     *   <li>a close in the same block as the acquisition, after it, with no {@code return},
     *       {@code throw}, {@code break} or {@code continue} between them and no call chained on a
     *       call result ({@code rr.getResource(p).getName()}), which can fail before the close runs.</li>
     * </ol>
     * A close inside a branch of that block does not qualify: it runs on one path only. A checked
     * exception from an ordinary intervening call is still treated as released: proving it leaks needs
     * exception-flow analysis this visitor does not have, and flagging every
     * {@code rr.commit(); rr.close();} would drown the finding that matters.
     */
    private boolean isReleased(Node acquisition, String varName, Set<String> closeMethods) {
        if (varName == null) {
            return false;
        }
        MethodDeclaration method = findEnclosingMethod(acquisition);
        if (method == null) {
            return false;
        }
        for (MethodCallExpr call : method.findAll(MethodCallExpr.class)) {
            if (!releases(call, varName, closeMethods)) {
                continue;
            }
            if (!isAfter(call, acquisition)) {
                continue; // a close before the acquisition releases some other object
            }
            if (guaranteesRelease(call, acquisition)) {
                return true;
            }
        }
        return isReleasedByDeactivate(acquisition, varName, closeMethods);
    }

    /**
     * True when a <em>field</em> is released by a close/logout written directly in the component's
     * {@code @Deactivate} method, and the acquisition this finding is about is the component-owned
     * value that field holds.
     *
     * <p>{@code @Activate} acquires into the field, {@code @Deactivate} releases it: the object lives
     * exactly as long as the component instance, so no method-scoped close can exist and the
     * intra-method search above is structurally unable to see the release. This is the only
     * cross-method release accepted, and every part of it is checked:
     * <ul>
     *   <li>the variable must be a field of this class, and no parameter or local of the acquiring
     *       method may shadow it — a local is still judged by the method-scoped rules, so a local that
     *       only shares a name with a field closed elsewhere keeps reporting;</li>
     *   <li>the acquisition must be the one that populates the field: the acquiring method carries
     *       {@code @Activate}/{@code @Modified}, is reached by name from one, or is a setup method
     *       nothing in the class calls ({@code open()}). A field a request path assigns — a method
     *       called from a handler — is not component-owned state released at teardown, so it keeps
     *       reporting;</li>
     *   <li>the release must be a statement of the {@code @Deactivate} method itself, not a call into
     *       a helper: a helper can be invoked from anywhere (a request thread), so it proves nothing
     *       about teardown. Nor may a {@code return}/{@code throw} earlier in {@code @Deactivate}
     *       skip it.</li>
     * </ul>
     */
    private boolean isReleasedByDeactivate(Node acquisition, String varName, Set<String> closeMethods) {
        String name = simpleName(varName);
        if (name.isBlank()) {
            return false;
        }
        MethodDeclaration acquiring = findEnclosingMethod(acquisition);
        if (acquiring == null) {
            return false;
        }
        ClassOrInterfaceDeclaration type = acquiring.findAncestor(ClassOrInterfaceDeclaration.class).orElse(null);
        if (type == null || !isField(type, acquiring, name)) {
            return false;
        }
        if (!isActivationPath(acquiring, type)) {
            return false;
        }
        MethodDeclaration deactivate = type.getMethods().stream()
                .filter(method -> hasAnnotation(method, DEACTIVATE_ANNOTATION))
                .findFirst().orElse(null);
        if (deactivate == null || declaresLocal(deactivate, name)) {
            return false;
        }
        for (MethodCallExpr call : deactivate.findAll(MethodCallExpr.class)) {
            if (releases(call, name, closeMethods) && runsAtTeardown(deactivate, call)) {
                return true;
            }
        }
        return false;
    }

    /** True when {@code name} is a field of this class and the acquiring method does not shadow it. */
    private static boolean isField(ClassOrInterfaceDeclaration type, MethodDeclaration acquiring, String name) {
        boolean declared = type.getFields().stream()
                .anyMatch(field -> field.getVariables().stream()
                        .anyMatch(variable -> variable.getNameAsString().equals(name)));
        if (!declared) {
            return false;
        }
        boolean shadowed = acquiring.getParameters().stream()
                .anyMatch(parameter -> parameter.getNameAsString().equals(name))
                || acquiring.findAll(VariableDeclarator.class).stream()
                .anyMatch(variable -> variable.getNameAsString().equals(name));
        return !shadowed;
    }

    /**
     * True when the acquiring method is how the component populates the field, rather than a path a
     * request can take:
     * <ul>
     *   <li>it carries {@code @Activate}/{@code @Modified}, or is reached by name from a method that
     *       does ({@code activate() -> init()});</li>
     *   <li>or nothing in this class calls it, so the only thing that can run it is the container
     *       activating the component (or a test) — the {@code open()} / {@code bind()} setup method
     *       idiom.</li>
     * </ul>
     * A method a request handler calls is neither: {@code open()} called from {@code render()} is on
     * a request path, so the acquisition keeps reporting. The limitation is honest — a public setup
     * method invoked only from another compilation unit looks uncalled here — and is bounded: the
     * field storage itself is still reported by AEM-QUAL-004.
     */
    private boolean isActivationPath(MethodDeclaration method, ClassOrInterfaceDeclaration type) {
        if (isLifecycleAnnotated(method)) {
            return true;
        }
        return callersOf(method, type).isEmpty() || reachesLifecycle(method, type, new HashSet<>());
    }

    /** True when some chain of same-class callers leads to an activation entry point. */
    private boolean reachesLifecycle(MethodDeclaration method, ClassOrInterfaceDeclaration type,
                                     Set<String> visited) {
        if (isLifecycleAnnotated(method)) {
            return true;
        }
        if (!visited.add(signature(method))) {
            return false;
        }
        for (MethodDeclaration caller : callersOf(method, type)) {
            if (reachesLifecycle(caller, type, visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLifecycleAnnotated(MethodDeclaration method) {
        return ACTIVATION_ANNOTATIONS.stream().anyMatch(annotation -> hasAnnotation(method, annotation));
    }

    /** The methods of this class that call {@code method} by name and arity, excluding itself. */
    private List<MethodDeclaration> callersOf(MethodDeclaration method,
                                              ClassOrInterfaceDeclaration type) {
        List<MethodDeclaration> callers = new ArrayList<>();
        for (MethodCallExpr call : type.findAll(MethodCallExpr.class)) {
            if (!call.getNameAsString().equals(method.getNameAsString())
                    || call.getArguments().size() != method.getParameters().size()) {
                continue;
            }
            MethodDeclaration caller = findEnclosingMethod(call);
            if (caller != null && caller != method) {
                callers.add(caller);
            }
        }
        return callers;
    }

    private static String signature(MethodDeclaration method) {
        return method.getNameAsString() + "/" + method.getParameters().size();
    }

    private static boolean hasAnnotation(MethodDeclaration method, String annotationName) {
        return method.getAnnotations().stream()
                .anyMatch(annotation -> simpleName(annotation.getNameAsString()).equals(annotationName));
    }

    /** A parameter or local of the method, which would make the name a different object. */
    private static boolean declaresLocal(MethodDeclaration method, String name) {
        return method.getParameters().stream().anyMatch(parameter -> parameter.getNameAsString().equals(name))
                || method.findAll(VariableDeclarator.class).stream()
                .anyMatch(variable -> variable.getNameAsString().equals(name));
    }

    /**
     * True when the close is reached by the normal statement flow of the teardown method: not inside
     * a lambda, and not preceded by a {@code return} or {@code throw} at the same level.
     */
    private static boolean runsAtTeardown(MethodDeclaration method,
                                          com.github.javaparser.ast.expr.MethodCallExpr close) {
        if (close.findAncestor(com.github.javaparser.ast.expr.LambdaExpr.class).isPresent()) {
            return false;
        }
        com.github.javaparser.ast.stmt.BlockStmt body = method.getBody().orElse(null);
        if (body == null) {
            return false;
        }
        com.github.javaparser.ast.stmt.Statement at = enclosingStatement(close, body);
        if (at == null) {
            return false;
        }
        int index = body.getStatements().indexOf(at);
        for (int i = 0; i < index; i++) {
            if (exitsEarly(body.getStatements().get(i))) {
                return false;
            }
        }
        return true;
    }

    /** The statement of {@code block} that contains {@code node}, however deeply it is nested. */
    private static com.github.javaparser.ast.stmt.Statement enclosingStatement(Node node,
                                                                             com.github.javaparser.ast.stmt.BlockStmt block) {
        Node current = node;
        while (current != null && current.getParentNode().orElse(null) != block) {
            current = current.getParentNode().orElse(null);
        }
        return current instanceof com.github.javaparser.ast.stmt.Statement statement ? statement : null;
    }

    /** The bare name of a field access written as {@code this.field}. */
    private static String simpleName(String name) {
        if (name == null) {
            return "";
        }
        String trimmed = name.trim();
        return trimmed.startsWith("this.") ? trimmed.substring("this.".length()) : trimmed;
    }

    /** True when this call releases the named variable: {@code var.close()}, or a helper closing it. */
    private boolean releases(MethodCallExpr call, String varName, Set<String> closeMethods) {
        if (closeMethods.contains(call.getNameAsString()) && call.getArguments().isEmpty()
                && call.getScope().map(scope -> refersTo(scope, varName)).orElse(false)) {
            return true;
        }
        return closesViaHelper(call, varName, closeMethods);
    }

    /** True when the expression names the variable, with or without a {@code this.} qualifier. */
    private static boolean refersTo(Expression scope, String varName) {
        String text = simpleName(scope.toString());
        return !text.isEmpty() && text.equals(simpleName(varName));
    }

    /**
     * True when the call hands the variable to a method that closes it. Narrow on purpose: the helper
     * must be declared in this compilation unit and close the parameter it receives at that position,
     * or be commons-io's {@code IOUtils.closeQuietly(resource)}. A helper in another module is not
     * proof of anything, and guessing would hide a real leak.
     */
    private boolean closesViaHelper(MethodCallExpr call, String varName, Set<String> closeMethods) {
        List<Expression> arguments = call.getArguments();
        int position = -1;
        for (int i = 0; i < arguments.size(); i++) {
            if (arguments.get(i) instanceof com.github.javaparser.ast.expr.NameExpr name
                    && name.getNameAsString().equals(varName)) {
                position = i;
                break;
            }
        }
        if (position < 0) {
            return false;
        }
        String name = call.getNameAsString();
        if (name.equals("closeQuietly") && call.getScope()
                .map(scope -> scope.toString().endsWith("IOUtils")).orElse(false)) {
            return true; // commons-io: closes and swallows the exception
        }
        MethodDeclaration helper = findHelperDeclaration(call, name, arguments.size());
        if (helper == null || helper.getParameters().size() <= position) {
            return false;
        }
        String parameter = helper.getParameters().get(position).getNameAsString();
        return helper.findAll(MethodCallExpr.class).stream()
                .anyMatch(inner -> closeMethods.contains(inner.getNameAsString())
                        && inner.getArguments().isEmpty()
                        && inner.getScope().map(scope -> scope.toString().equals(parameter)).orElse(false));
    }

    private static MethodDeclaration findHelperDeclaration(MethodCallExpr call, String name, int arity) {
        return call.findCompilationUnit()
                .flatMap(cu -> cu.findAll(MethodDeclaration.class).stream()
                        .filter(method -> method.getNameAsString().equals(name)
                                && method.getParameters().size() == arity)
                        .reduce((first, second) -> first))
                .orElse(null);
    }

    /**
     * True when the close runs on every path that leaves the acquisition: in a {@code finally} that
     * covers it, or as a tail statement of its block with nothing between that can exit or fail.
     */
    private static boolean guaranteesRelease(MethodCallExpr close, Node acquisition) {
        for (TryStmt tryStmt : coveringTries(acquisition)) {
            if (tryStmt.getFinallyBlock().map(block -> block.isAncestorOf(close)).orElse(false)) {
                return true;
            }
        }
        return isTailOfSameBlock(close, acquisition);
    }

    /**
     * The {@code try} statements whose {@code finally} would run for this acquisition: the ones it sits
     * inside, and a {@code try} written directly after it in the same block (the common
     * acquire-then-try/finally idiom).
     */
    private static List<TryStmt> coveringTries(Node acquisition) {
        List<TryStmt> tries = new ArrayList<>();
        Node current = acquisition;
        while (current != null) {
            if (current instanceof TryStmt tryStmt) {
                tries.add(tryStmt);
            }
            current = current.getParentNode().orElse(null);
        }
        com.github.javaparser.ast.stmt.BlockStmt block =
                acquisition.findAncestor(com.github.javaparser.ast.stmt.BlockStmt.class).orElse(null);
        com.github.javaparser.ast.stmt.Statement statement = block == null ? null : directStatement(acquisition, block);
        if (block != null && statement != null) {
            NodeList<com.github.javaparser.ast.stmt.Statement> statements = block.getStatements();
            int index = statements.indexOf(statement);
            for (int i = index + 1; i < statements.size(); i++) {
                if (statements.get(i) instanceof TryStmt tryStmt) {
                    tries.add(tryStmt);
                }
            }
        }
        return tries;
    }

    /** The close is an unconditional tail statement of the acquisition's own block. */
    private static boolean isTailOfSameBlock(MethodCallExpr close, Node acquisition) {
        com.github.javaparser.ast.stmt.BlockStmt block =
                acquisition.findAncestor(com.github.javaparser.ast.stmt.BlockStmt.class).orElse(null);
        if (block == null) {
            return false;
        }
        com.github.javaparser.ast.stmt.Statement from = directStatement(acquisition, block);
        com.github.javaparser.ast.stmt.Statement to = directStatement(close, block);
        if (from == null || to == null) {
            return false; // one of them sits inside a branch: not the same path
        }
        NodeList<com.github.javaparser.ast.stmt.Statement> statements = block.getStatements();
        int fromIndex = statements.indexOf(from);
        int toIndex = statements.indexOf(to);
        if (fromIndex < 0 || toIndex <= fromIndex) {
            return false;
        }
        for (int i = fromIndex + 1; i < toIndex; i++) {
            com.github.javaparser.ast.stmt.Statement statement = statements.get(i);
            if (exitsEarly(statement) || callsIntoResult(statement)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The statement of {@code block} that contains {@code node}, or null when it is nested in a branch
     * of that block (an {@code if}/{@code loop}/{@code try}/lambda runs on a path of its own).
     */
    private static com.github.javaparser.ast.stmt.Statement directStatement(Node node,
                                                                          com.github.javaparser.ast.stmt.BlockStmt block) {
        Node current = node;
        while (current != null) {
            Node parent = current.getParentNode().orElse(null);
            if (parent == null) {
                return null;
            }
            if (parent == block) {
                return current instanceof com.github.javaparser.ast.stmt.Statement statement ? statement : null;
            }
            if (parent instanceof com.github.javaparser.ast.stmt.IfStmt
                    || parent instanceof com.github.javaparser.ast.stmt.ForStmt
                    || parent instanceof com.github.javaparser.ast.stmt.ForEachStmt
                    || parent instanceof com.github.javaparser.ast.stmt.WhileStmt
                    || parent instanceof com.github.javaparser.ast.stmt.DoStmt
                    || parent instanceof com.github.javaparser.ast.stmt.SwitchStmt
                    || parent instanceof TryStmt
                    || parent instanceof com.github.javaparser.ast.expr.LambdaExpr
                    || parent instanceof com.github.javaparser.ast.stmt.CatchClause) {
                return null;
            }
            current = parent;
        }
        return null;
    }

    /** True when the statement leaves the method (or the loop) before the close could run. */
    private static boolean exitsEarly(com.github.javaparser.ast.stmt.Statement statement) {
        return statement.findAll(com.github.javaparser.ast.stmt.ReturnStmt.class).stream()
                .anyMatch(node -> !inNestedCallable(node, statement))
                || statement.findAll(com.github.javaparser.ast.stmt.ThrowStmt.class).stream()
                .anyMatch(node -> !inNestedCallable(node, statement))
                || !statement.findAll(com.github.javaparser.ast.stmt.BreakStmt.class).isEmpty()
                || !statement.findAll(com.github.javaparser.ast.stmt.ContinueStmt.class).isEmpty();
    }

    /** True when the statement calls a method on the result of another call, which can fail first. */
    private static boolean callsIntoResult(com.github.javaparser.ast.stmt.Statement statement) {
        return statement.findAll(MethodCallExpr.class).stream()
                .anyMatch(call -> call.getScope().filter(Expression::isMethodCallExpr).isPresent());
    }

    /** True when the node exits a lambda nested in the statement rather than the enclosing method. */
    private static boolean inNestedCallable(Node node, com.github.javaparser.ast.stmt.Statement boundary) {
        Node current = node;
        while (current != null && current != boundary) {
            if (current instanceof com.github.javaparser.ast.expr.LambdaExpr) {
                return true;
            }
            current = current.getParentNode().orElse(null);
        }
        return false;
    }

    /**
     * True when the receiver of an {@code adaptTo(Session.class)} is a resolver this method owns and
     * releases. Closing the owning resolver releases the adapted session, so that is not a leak — the
     * same ownership test PERF-001 applies to the resolver, so the two rules cannot disagree.
     */
    private boolean isReceiverReleased(MethodCallExpr adaptTo, Set<String> factoryReceivers) {
        Expression scope = adaptTo.getScope().orElse(null);
        if (scope == null || !scope.isNameExpr()) {
            return false;
        }
        String receiver = scope.asNameExpr().getNameAsString();
        if (!isOwnedReceiver(receiver, adaptTo, factoryReceivers)) {
            return false;
        }
        return isReleased(adaptTo, receiver, RESOLVER_CLOSE_METHODS);
    }

    /** A local resolver this method acquired from a factory, as opposed to a borrowed one. */
    private boolean isOwnedReceiver(String receiver, Node context, Set<String> factoryReceivers) {
        MethodDeclaration method = findEnclosingMethod(context);
        if (method == null) {
            return false;
        }
        Expression value = latestValueBefore(receiver, context, method);
        return value instanceof MethodCallExpr acquisition
                && isResourceResolverFactoryCall(acquisition, acquisition.getNameAsString(), factoryReceivers);
    }

    /**
     * The expression that last gave the name its value before this point — an initializer or an
     * assignment. A bare {@code null} placeholder is skipped: the resolver declared
     * {@code ResourceResolver resolver = null;} is acquired later, usually inside the {@code try}.
     */
    private static Expression latestValueBefore(String name, Node context, MethodDeclaration method) {
        long limit = position(context);
        Expression latest = null;
        long latestPosition = -1;
        for (VariableDeclarator declarator : method.findAll(VariableDeclarator.class)) {
            if (!declarator.getNameAsString().equals(name) || declarator.getInitializer().isEmpty()) {
                continue;
            }
            Expression value = declarator.getInitializer().get();
            long at = position(declarator);
            if (value.isNullLiteralExpr() || at > limit || at <= latestPosition) {
                continue;
            }
            latestPosition = at;
            latest = value;
        }
        for (com.github.javaparser.ast.expr.AssignExpr assign : method.findAll(com.github.javaparser.ast.expr.AssignExpr.class)) {
            if (!assign.getTarget().toString().equals(name) || assign.getValue().isNullLiteralExpr()) {
                continue;
            }
            long at = position(assign);
            if (at > limit || at <= latestPosition) {
                continue;
            }
            latestPosition = at;
            latest = assign.getValue();
        }
        return latest;
    }

    private boolean isDirectlyReturned(Node node) {
        Node current = node;
        while (current != null) {
            if (current instanceof com.github.javaparser.ast.stmt.ReturnStmt) {
                return true;
            }
            if (current instanceof MethodDeclaration) {
                break;
            }
            current = current.getParentNode().orElse(null);
        }
        return false;
    }

    private boolean isReturnedFromMethod(Node scope, String varName) {
        if (scope instanceof MethodDeclaration md && varName != null) {
            for (com.github.javaparser.ast.stmt.ReturnStmt ret : md.findAll(com.github.javaparser.ast.stmt.ReturnStmt.class)) {
                if (ret.getExpression().isPresent() && ret.getExpression().get().toString().equals(varName)) {
                    return true;
                }
            }
        }
        return false;
    }
}
