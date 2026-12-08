package io.github.rohithv16.aem.analyser.core.util;

import java.util.Locale;

/**
 * Formats a byte limit for a diagnostic.
 *
 * <p>{@code --max-file-size} is declared in bytes, so a message must never round the user's own
 * setting into a different unit: a 100-byte limit reported as "0 MiB" tells the reader their
 * configuration is zero. Sub-MiB limits are printed in bytes; MiB-sized limits keep the familiar
 * unit while still naming the exact byte count the run used.
 */
public final class ByteSize {

    private static final long MIB = 1024L * 1024L;

    private ByteSize() {
    }

    /** The limit as the user set it, e.g. {@code 512 bytes} or {@code 10485760 bytes (10 MiB)}. */
    public static String formatLimit(long bytes) {
        if (bytes < MIB) {
            return bytes + " bytes";
        }
        return bytes + " bytes (" + String.format(Locale.ROOT, "%d MiB", bytes / MIB) + ")";
    }
}
