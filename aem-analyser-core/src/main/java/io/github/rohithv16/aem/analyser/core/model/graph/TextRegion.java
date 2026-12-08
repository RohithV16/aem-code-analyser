package io.github.rohithv16.aem.analyser.core.model.graph;

/**
 * A rectangular source text region with 1-based coordinates.
 *
 * <p>A region on a single line always spans at least one character ({@code endColumn > startColumn}):
 * every exporter maps these coordinates into a consumer format that treats an empty range as
 * "nothing to highlight", and the JSON document used to publish one while SARIF and Sonar widened it
 * on their own.
 */
public record TextRegion(int startLine, int startColumn, int endLine, int endColumn) {

    public static TextRegion forWholeFile() {
        return new TextRegion(1, 1, 1, 2);
    }

    /**
     * True when the region is the whole-file sentinel: a file-level finding that carries no line of
     * its own. A line-scoped filter (e.g. {@code --changed-only}) must treat it as "the file changed",
     * not as "line 1 changed", or every file-level finding disappears whenever the edit is below
     * line 1.
     */
    public boolean isWholeFileSpan() {
        return startLine == 1 && endLine == 1 && startColumn == 1 && endColumn == 2;
    }

    public static TextRegion forLine(int line) {
        int l = Math.max(1, line);
        return new TextRegion(l, 1, l, 2);
    }

    public TextRegion {
        if (startLine < 1) {
            startLine = 1;
        }
        if (startColumn < 1) {
            startColumn = 1;
        }
        if (endLine < startLine) {
            endLine = startLine;
        }
        // A region on one line always covers at least one character. Rules that report a whole line
        // built TextRegion(line, 1, line, 1), which SARIF and Sonar silently widened while the JSON
        // document published an empty startColumn == endColumn span (#134). Normalising here makes
        // every exporter describe the same non-empty range by construction.
        if (endLine == startLine && endColumn <= startColumn) {
            endColumn = startColumn + 1;
        } else if (endColumn < startColumn) {
            endColumn = startColumn;
        }
    }
}
