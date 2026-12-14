package com.lcodexs.coursealarm;

import android.content.Context;

/** The public APK has no timetable sync receiver, provider or scheduled worker. */
final class CourseAutoSyncHost {
    static final boolean AVAILABLE = false;

    private CourseAutoSyncHost() { }

    static void install(Context app) { }
}
