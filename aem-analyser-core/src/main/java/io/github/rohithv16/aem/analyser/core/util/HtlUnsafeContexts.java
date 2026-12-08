package io.github.rohithv16.aem.analyser.core.util;

import java.util.regex.Pattern;

/**
 * Decides whether an {@code @ context='unsafe'} occurrence can actually bypass HTL's contextual
 * escaping on a rendered template.
 *
 * <p>Not every {@code unsafe} context is an XSS sink, and two idioms that ship in production AEM
 * look identical to a regex over the file:
 *
 * <ul>
 *   <li><b>{@code data-sly-element}</b> — the expression supplies an element <em>name</em>, never
 *       output text. HTL validates the name against the HTML element set and falls back to
 *       {@code div}, so an attacker cannot inject markup through it. Escaping the value is
 *       meaningless because it is not written to the response stream as text.</li>
 *   <li><b>JSON-LD / {@code application/ld+json} script blocks</b> — HTL offers no JSON context, so
 *       the whole block body is emitted with {@code unsafe} by convention (Adobe's own Core
 *       Components and the "add structured data" guidance do exactly this). The block is data, not
 *       executable script, and no safer context exists to recommend.</li>
 * </ul>
 *
 * <p>Everything else — attributes ({@code src}, {@code content}, {@code href}), script bodies that
 * run JavaScript, element text — stays a real sink and must keep firing.
 */
public final class HtlUnsafeContexts {

    /** A start-tag prefix whose current attribute is {@code data-sly-element}. */
    private static final Pattern ELEMENT_NAME_ATTRIBUTE = Pattern.compile(
            "(?s)\\bdata-sly-element\\s*=\\s*[\"']?[^\"'>]*$");

    /** The {@code type} attribute that makes a script block structured data rather than code. */
    private static final Pattern JSON_LD_SCRIPT_TYPE = Pattern.compile(
            "(?i)\\btype\\s*=\\s*[\"']application/ld\\+json[\"']");

    private HtlUnsafeContexts() {
    }

    /**
     * Returns {@code true} when the {@code context='unsafe'} at {@code offset} cannot become
     * injected markup: it names an element, or it is the entire body of a JSON-LD script block.
     *
     * @param content full template text
     * @param offset  offset of the {@code @} that starts the unsafe context option
     */
    public static boolean isInert(String content, int offset) {
        if (content == null || offset < 0 || offset >= content.length()) {
            return false;
        }
        int lastOpen = content.lastIndexOf('<', offset - 1);
        int lastClose = content.lastIndexOf('>', offset - 1);
        if (lastOpen > lastClose) {
            // Inside a start tag: only the element-name attribute is inert.
            return ELEMENT_NAME_ATTRIBUTE.matcher(content.substring(lastOpen, offset)).find();
        }
        return isJsonLdBody(content, offset);
    }

    /** True when the expression is the whole body of a single {@code <script type="application/ld+json">}. */
    private static boolean isJsonLdBody(String content, int offset) {
        int scriptOpen = content.lastIndexOf("<script", offset);
        if (scriptOpen < 0) {
            return false;
        }
        int scriptClose = content.lastIndexOf("</script", offset);
        if (scriptClose > scriptOpen) {
            return false;
        }
        int tagEnd = content.indexOf('>', scriptOpen);
        if (tagEnd < 0 || tagEnd >= offset
                || !JSON_LD_SCRIPT_TYPE.matcher(content.substring(scriptOpen, tagEnd + 1)).find()) {
            return false;
        }
        // The expression must open the block body: nothing but whitespace between the tag and the
        // '${' that starts the expression.
        int expressionStart = content.lastIndexOf("${", offset);
        if (expressionStart <= tagEnd || !content.substring(tagEnd + 1, expressionStart).isBlank()) {
            return false;
        }
        // ...and close it: white space, then </script> immediately after the expression.
        int expressionEnd = content.indexOf('}', offset);
        if (expressionEnd < 0) {
            return false;
        }
        int next = expressionEnd + 1;
        while (next < content.length() && Character.isWhitespace(content.charAt(next))) {
            next++;
        }
        return content.startsWith("</script", next);
    }
}
