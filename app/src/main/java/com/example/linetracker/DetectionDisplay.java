package com.example.linetracker;

import java.util.Locale;

/** Display-only formatting and colors. Does not affect ball or swing decisions. */
final class DetectionDisplay {
    static int color(boolean strike) { return strike ? 0xffffff00 : 0xff00ff00; }
    static String radiusText(float radius) { return String.format(Locale.US, "%.1f", radius); }
}
