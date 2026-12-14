package com.lcodexs.coursealarm;

import android.content.Context;
import android.database.Cursor;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;

/** Host-side snapshots. Reading a destination never changes the calendar's selected timetable. */
final class CourseSyncTargets {
    static final Object WRITE_LOCK = new Object(); // selection and final import share the same order
    final long id;
    final String identity, name;
    final TableCtx table;

    static final class Choice {
        final String owner, revision;
        final CourseSyncTargets target;
        Choice(String owner, String revision, CourseSyncTargets target) {
            this.owner = owner; this.revision = revision; this.target = target;
        }
    }

    private CourseSyncTargets(long id, Object row, CalendarBackend backend) throws Exception {
        this.id = id;
        identity = TableSettings.identity(id, row, CalendarBackend.LOCAL.equals(backend.authority));
        Object display = Ref.callName(row, "getCalendarDisplayName");
        name = display == null || display.toString().trim().isEmpty() ? "课表 " + id : display.toString();
        table = TableCtx.fromMetadata(id, name, String.valueOf(Ref.callName(row, "getCalendarJsonExtensions")));
        table.backendAuthority = backend.authority;
    }

    static CourseSyncTargets get(Context context, long id, String expected) throws Exception {
        CourseSyncTargets target = new CourseSyncTargets(id, HostEntities.calendar(context, id),
                CalendarBackend.current(context));
        if (!target.identity.equals(expected)) throw new IllegalStateException("目标课表已变化，请重新选择同步到的课表");
        return target;
    }

    static CourseSyncTargets selected(Context context, long ownerId, String owner, Bundle status) throws Exception {
        return get(context, status.getLong("calendarId", ownerId), status.getString("targetIdentity", owner));
    }

    static List<CourseSyncTargets> choices(Context context) throws Exception {
        List<CourseSyncTargets> result = new ArrayList<>();
        CalendarBackend backend = CalendarBackend.current(context);
        HostEntities.CursorReader reader = new HostEntities.CursorReader(context);
        try (Cursor rows = context.getContentResolver().query(backend.uri("calendars"),
                null, "deleted=0", null, "_id ASC")) {
            if (rows == null) throw new IllegalStateException("无法读取日历的课表列表");
            int id = rows.getColumnIndexOrThrow("_id"), account = rows.getColumnIndexOrThrow("account_name");
            while (rows.moveToNext()) {
                String value = rows.getString(account);
                if (value == null || !(value.contains("course") || value.contains("kebiao"))) continue;
                try { result.add(new CourseSyncTargets(rows.getLong(id), reader.read(rows, "Calendar"), backend)); }
                catch (org.json.JSONException | IllegalArgumentException | IllegalStateException invalidTable) { /* not an editable timetable */ }
            }
        }
        return result;
    }

}
