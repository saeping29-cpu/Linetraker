package com.example.linetracker;

import java.util.Locale;

/** Display-only formatting and colors. Does not affect ball or swing decisions. */
final class DetectionDisplay {
    static int color(boolean strike) { return strike ? 0xffffff00 : 0xff00ff00; }
    static int forecastColor(PitchForecastModel.Call call) {
        if(call==PitchForecastModel.Call.STRIKE)return color(true);
        if(call==PitchForecastModel.Call.BALL)return color(false);
        return 0xffffffff;
    }
    static String radiusText(float radius) { return String.format(Locale.US, "%.1f", radius); }
}
