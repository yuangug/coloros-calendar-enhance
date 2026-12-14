package com.lcodexs.coursealarm;

import android.graphics.Canvas;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.List;

/** The 16.x helper reads the week from TableView; 17.x passes it explicitly. */
final class CourseItemDraw {
    private static final String NAME = "drawCourse$drawCourseItem";
    final Method method;
    final int canvasIndex, courseIndex;

    private CourseItemDraw(Method method) {
        this.method = method;
        canvasIndex = method.getParameterCount() == 6 ? 2 : 1;
        courseIndex = canvasIndex + 2;
    }

    static CourseItemDraw resolve(Class<?> table) {
        Class<?> entity = Ref.cls(table.getClassLoader(),
                "com.android.calendar.card.schooltimetable.entity.CourseEntity");
        if (entity == null) return null;
        Method method = Ref.methodOf(table, NAME, table, int.class, Canvas.class, List.class, entity, boolean.class);
        if (method == null)
            method = Ref.methodOf(table, NAME, table, Canvas.class, List.class, entity, boolean.class);
        return method != null && Modifier.isStatic(method.getModifiers()) && method.getReturnType() == void.class
                ? new CourseItemDraw(method) : null;
    }

    void drawPreview(Object table, int week, Canvas canvas, Object course) throws ReflectiveOperationException {
        if (canvasIndex == 2) method.invoke(null, table, week, canvas, Collections.emptyList(), course, false);
        else method.invoke(null, table, canvas, Collections.emptyList(), course, false);
    }
}
