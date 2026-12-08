package io.github.rohithv16.aem.analyser.core.model.graph;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Issue #134: every exporter maps {@link TextRegion} onto its own coordinate system, so a region
 * must already be a non-empty span. A whole-line finding used to be {@code (line, 1, line, 1)}:
 * SARIF and Sonar widened it to one character on their own and the JSON document published an empty
 * range, so the same finding described different text in different formats.
 */
class TextRegionTest {

    @Test
    void aWholeLineRegionCoversOneCharacter() {
        TextRegion region = new TextRegion(10, 1, 10, 1);

        assertEquals(10, region.startLine());
        assertEquals(1, region.startColumn());
        assertEquals(10, region.endLine());
        assertEquals(2, region.endColumn(), "a same-line span must contain at least one character");
    }

    @Test
    void aSingleColumnRegionIsWidenedToOneCharacter() {
        TextRegion region = new TextRegion(4, 7, 4, 7);

        assertEquals(7, region.startColumn());
        assertEquals(8, region.endColumn());
    }

    @Test
    void anOrdinarySameLineRegionIsUnchanged() {
        TextRegion region = new TextRegion(4, 3, 4, 8);

        assertEquals(3, region.startColumn());
        assertEquals(8, region.endColumn());
    }

    @Test
    void aRegionEndingBeforeItStartsIsClampedNotWidenedOnAnotherLine() {
        TextRegion region = new TextRegion(2, 9, 5, 4);

        assertEquals(2, region.startLine());
        assertEquals(5, region.endLine());
        assertEquals(9, region.startColumn());
        assertEquals(9, region.endColumn());
    }

    @Test
    void factoryRegionsAreAlreadyNonEmpty() {
        assertEquals(2, TextRegion.forWholeFile().endColumn());
        assertEquals(2, TextRegion.forLine(7).endColumn());
    }
}
