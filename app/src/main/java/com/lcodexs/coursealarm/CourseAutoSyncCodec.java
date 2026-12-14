package com.lcodexs.coursealarm;

import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.BitSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Small, versioned payload shared by the calendar hook process and the module worker. */
final class CourseAutoSyncCodec {
    private CourseAutoSyncCodec() { }

    static String encodeCourses(List<Course> courses, int weekCount) throws Exception {
        if (courses == null || courses.isEmpty() || courses.size() > 2000)
            throw new IllegalArgumentException("自动同步没有有效课程");
        JSONArray rows = new JSONArray();
        for (Course course : courses) {
            if (course == null || course.name == null || course.name.trim().isEmpty()
                    || course.day < 0 || course.day > 6 || course.startNode < 0
                    || course.endNode < course.startNode || course.lastWeek() > weekCount)
                throw new IllegalArgumentException("自动同步课程数据无效");
            JSONArray weeks = new JSONArray();
            for (int week = course.weeks.nextSetBit(1); week >= 0; week = course.weeks.nextSetBit(week + 1)) {
                if (week > weekCount) throw new IllegalArgumentException("课程周次超出课表范围");
                weeks.put(week);
            }
            if (weeks.length() == 0) throw new IllegalArgumentException("课程缺少周次");
            rows.put(new JSONObject().put("name", course.name.trim()).put("teacher", safe(course.teacher))
                    .put("room", safe(course.room)).put("day", course.day).put("start", course.startNode)
                    .put("end", course.endNode).put("color", course.color).put("weeks", weeks));
        }
        String result = rows.toString();
        if (result.length() > 400000) throw new IllegalArgumentException("自动同步课表数据过大");
        return result;
    }

    static List<Course> decodeCourses(String encoded, int weekCount, int periods) throws Exception {
        if (encoded == null || encoded.isEmpty() || encoded.length() > 400000)
            throw new IllegalArgumentException("自动同步课程数据为空或过大");
        JSONArray rows = new JSONArray(encoded);
        if (rows.length() == 0 || rows.length() > 2000)
            throw new IllegalArgumentException("自动同步课程数量无效");
        java.util.ArrayList<Course> result = new java.util.ArrayList<>(rows.length());
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            Course course = new Course();
            course.name = row.getString("name").trim();
            course.teacher = row.optString("teacher", "");
            course.room = row.optString("room", "");
            course.day = row.getInt("day");
            course.startNode = row.getInt("start");
            course.endNode = row.getInt("end");
            course.color = row.optInt("color", 4);
            if (course.name.isEmpty() || course.day < 0 || course.day > 6 || course.startNode < 0
                    || course.endNode < course.startNode || course.endNode >= periods)
                throw new IllegalArgumentException("自动同步课程字段无效：第 " + (i + 1) + " 条");
            JSONArray selected = row.getJSONArray("weeks");
            for (int j = 0; j < selected.length(); j++) {
                int week = selected.getInt(j);
                if (week < 1 || week > weekCount) throw new IllegalArgumentException("自动同步课程周次无效");
                course.weeks.set(week);
            }
            if (course.weeks.isEmpty()) throw new IllegalArgumentException("自动同步课程缺少周次");
            result.add(course);
        }
        return result;
    }

    static String tableFingerprint(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        root.remove("sysVersion");
        return sha256(canonical(root).getBytes(StandardCharsets.UTF_8));
    }

    static String sign(String secret, String payload) throws Exception {
        byte[] key = Base64.decode(secret, Base64.NO_WRAP);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return Base64.encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    static boolean verify(String secret, String payload, String signature) {
        try {
            byte[] expected = Base64.decode(sign(secret, payload), Base64.NO_WRAP);
            byte[] actual = Base64.decode(signature, Base64.NO_WRAP);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception ignored) { return false; }
    }

    static String sha256(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder out = new StringBuilder(digest.length * 2);
        for (byte value : digest) out.append(String.format(Locale.ROOT, "%02x", value & 255));
        return out.toString();
    }

    private static String canonical(Object value) throws Exception {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            TreeSet<String> keys = new TreeSet<>();
            for (Iterator<String> it = object.keys(); it.hasNext();) keys.add(it.next());
            StringBuilder out = new StringBuilder("{");
            boolean first = true;
            for (String key : keys) {
                if (!first) out.append(',');
                first = false;
                out.append(JSONObject.quote(key)).append(':').append(canonical(object.get(key)));
            }
            return out.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < array.length(); i++) {
                if (i > 0) out.append(',');
                out.append(canonical(array.get(i)));
            }
            return out.append(']').toString();
        }
        if (value == JSONObject.NULL) return "null";
        if (value instanceof String) return JSONObject.quote((String) value);
        return String.valueOf(value);
    }

    private static String safe(String value) { return value == null ? "" : value.trim(); }
}
