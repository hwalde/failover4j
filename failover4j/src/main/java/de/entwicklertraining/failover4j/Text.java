package de.entwicklertraining.failover4j;

import java.time.Duration;
import java.util.Locale;

final class Text {

    private Text() {
    }

    static String duration(Duration d) {
        long ms = d.toMillis();
        if (ms < 1_000) return ms + " ms";
        if (ms < 120_000) return String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
        long minutes = d.toMinutes();
        return minutes < 120 ? minutes + " min" : d.toHours() + " h";
    }

    /** One line, not endless: provider errors can carry whole HTML pages. */
    static String shorten(String text) {
        if (text == null) return "";
        String line = text.replaceAll("\\s+", " ").strip();
        return line.length() <= 300 ? line : line.substring(0, 297) + "...";
    }
}
