package com.example.linetracker;

import android.graphics.RectF;

/** Fixed screen percentages selected for the current game layout. */
public final class DetectionRegion {
    public static final int LEFT = 42, TOP = 24, RIGHT = 58, BOTTOM = 75;
    private DetectionRegion() {}
    public static RectF bounds() {
        return new RectF(LEFT / 100f, TOP / 100f, RIGHT / 100f, BOTTOM / 100f);
    }
}
