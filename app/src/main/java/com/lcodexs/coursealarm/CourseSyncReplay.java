package com.lcodexs.coursealarm;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Shared contracts for replaying a successful interactive import. No Android or network access. */
final class CourseSyncReplay {
    static final String XIT_ORIGIN = "https://xgjwxt.xit.edu.cn";
    static final String XIT_COURSES = XIT_ORIGIN + "/jsxsd/xskb/xskb_list.do";
    static final String XIT_BASE = XIT_ORIGIN + "/jsxsd/";
    static final String XIT_CALENDAR = XIT_ORIGIN + "/jsxsd/jxzl/jxzl_query";

    enum Problem { TEMPORARY, REBIND, TARGET, INTERACTIVE, FAILED;
        boolean retry(int previousAttempts) { return this == TEMPORARY && previousAttempts < 2; }
        String state(int previousAttempts) {
            if (retry(previousAttempts)) return "等待重试";
            return switch (this) {
                case REBIND -> "需要重新绑定";
                case TARGET -> "请选择同步课表";
                case INTERACTIVE -> "需要手动操作";
                default -> "同步失败";
            };
        }
    }

    static Problem httpFailure(int status) {
        return status == 401 ? Problem.REBIND
                : status == 408 || status == 429 || status >= 500 && status < 600 ? Problem.TEMPORARY : Problem.FAILED;
    }

    static Problem pageFailure(String reason) {
        return switch (reason) {
            case "login" -> Problem.REBIND;
            case "menu" -> Problem.INTERACTIVE;
            case "temporary" -> Problem.TEMPORARY;
            default -> Problem.FAILED;
        };
    }

    static String xitMenuUrl(String captured) {
        if (captured != null && captured.length() <= 2048) try {
            java.net.URI url = new java.net.URI(captured);
            if ("https".equalsIgnoreCase(url.getScheme()) && "xgjwxt.xit.edu.cn".equalsIgnoreCase(url.getRawAuthority())
                    && "/jsxsd/xskb/xskb_list.do".equals(url.getRawPath()) && url.getRawFragment() == null)
                return url.toASCIIString();
        } catch (java.net.URISyntaxException ignored) {}
        return XIT_COURSES; // A legacy binding might contain only the portal or a different frame.
    }

    // Old bindings used the settings table as their destination. Never infer a different
    // calendar from the currently visible page, a display name, or a reused numeric ID.
    static String targetIdentity(JSONObject config) throws JSONException {
        return config.has("targetIdentity") ? config.getString("targetIdentity") : config.getString("identity");
    }

    static boolean matchesTarget(long expectedId, String expectedIdentity, String expectedRevision,
                                 long actualId, String actualIdentity, String actualRevision) {
        return expectedId > 0 && expectedId == actualId && expectedIdentity != null
                && expectedIdentity.equals(actualIdentity) && expectedRevision.equals(actualRevision);
    }

    static final class Failure extends Exception {
        final Problem problem;
        Failure(Problem problem, String message) { super(message); this.problem = problem; }
    }

    // Older bindings stored an array encoded as a string inside the configuration JSON.
    static JSONArray choices(JSONObject config) throws JSONException {
        Object raw = config.opt("selectionAnswers");
        if (raw instanceof JSONArray) return (JSONArray)raw;
        if (raw == null || raw == JSONObject.NULL) return new JSONArray();
        if (raw instanceof String) return new JSONArray((String)raw);
        throw new JSONException("绑定的教务选项格式无效");
    }

    static int selectedIndex(JSONObject config, String title, JSONArray options) throws Exception {
        JSONArray answers = choices(config);
        for (int i = 0; i < answers.length(); i++) {
            JSONObject answer = answers.getJSONObject(i);
            if (!title.equals(answer.optString("title"))) continue;
            return uniqueIndex(answer.getString("value"), options);
        }
        throw changedChoices();
    }

    private static int uniqueIndex(String label, JSONArray options) throws Exception {
        int match = -1;
        for (int j = 0; j < options.length(); j++) {
            if (!label.equals(options.getString(j))) continue;
            if (match != -1) throw changedChoices();
            match = j;
        }
        if (match < 0) throw changedChoices();
        return match;
    }

    static void checkPrompt(JSONObject msg) throws Exception {
        String title = msg.getString("title");
        if ((!title.contains("学年") && !title.contains("学期") && !title.contains("开学")
                && !title.contains("开始日期") && !title.contains("周数"))
                || (title + msg.optString("tip")).matches("(?is).*(密码|口令|验证码|账号|账户|学号|手机号|token|password|captcha).*"))
            throw new Failure(Problem.INTERACTIVE, "该学校需要人工输入身份信息或其他内容，请使用拾光手动导入");
    }

    private static boolean academicValue(String title, String value) {
        if (title.contains("日期") || title.contains("开学")) {
            if (value.isEmpty()) return true; // Some school adapters explicitly offer skipping the date.
            try { java.time.LocalDate.parse(value); return value.matches("20[0-9]{2}-[0-9]{2}-[0-9]{2}"); }
            catch (java.time.DateTimeException invalid) { return false; }
        }
        if (title.contains("周数")) return value.matches("[1-9]|[1-4][0-9]|5[0-5]");
        if (title.contains("学年")) return value.matches("20[0-9]{2}(?:[-/]20[0-9]{2})?");
        return value.matches("[1-3一二三春夏秋冬]|20[0-9]{2}(?:[-/]20[0-9]{2})?[-/][1-3]");
    }

    private static String alertKey(JSONObject m) throws Exception {
        byte[] bytes = java.security.MessageDigest.getInstance("SHA-256").digest(
                new JSONArray().put(m.getString("title")).put(m.optString("message")).put(m.optString("confirm"))
                        .toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder s = new StringBuilder();
        for (byte b : bytes) s.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }

    /** A successful foreground run is the only source of answers. Never persist arbitrary form input. */
    static final class Recorder {
        final JSONArray steps = new JSONArray();
        void record(JSONObject m, Object value) throws Exception {
            String type = m.getString("type"), title = m.getString("title");
            if (steps.length() >= 64 || title.length() > 256) throw changedChoices();
            if (value == null || Boolean.FALSE.equals(value)) throw new Failure(Problem.INTERACTIVE, "已取消绑定，原设置未变");
            JSONObject step = new JSONObject().put("type", type);
            switch (type) {
                case "alert" -> step.put("key", alertKey(m));
                case "choose" -> {
                    JSONArray options = m.getJSONArray("choices");
                    int i = value instanceof Number ? ((Number)value).intValue() : -1;
                    if (i < 0 || i >= options.length()) throw changedChoices();
                    String label = options.getString(i);
                    if (label.length() > 256 || uniqueIndex(label,options) != i) throw changedChoices();
                    step.put("title", title).put("value", label);
                }
                case "prompt" -> {
                    checkPrompt(m);
                    if (m.optBoolean("retry") && steps.length() > 0) {
                        JSONObject last = steps.getJSONObject(steps.length()-1);
                        if ("prompt".equals(last.optString("type")) && title.equals(last.optString("title")))
                            steps.remove(steps.length()-1);
                    }
                    // A rejected free-form value is never stored, even transiently in the trace.
                    step.put("title", title);
                    if (academicValue(title, String.valueOf(value))) step.put("value", String.valueOf(value));
                }
                default -> throw changedChoices();
            }
            steps.put(step);
        }
        JSONArray finish() throws Exception {
            for (int i=0; i<steps.length(); i++) {
                JSONObject s = steps.getJSONObject(i);
                if ("prompt".equals(s.getString("type")) && !s.has("value"))
                    throw new Failure(Problem.INTERACTIVE, "这项输入无法安全用于自动同步，请使用拾光手动导入");
            }
            return steps;
        }
    }

    static final class Answers {
        private final JSONObject config;
        private final JSONArray steps;
        private final java.util.Set<String> usedLegacyChoices = new java.util.HashSet<>();
        private int cursor;
        Answers(JSONObject config) throws JSONException {
            this.config = config;
            steps = config.has("dialogTrace") ? config.getJSONArray("dialogTrace") : null;
        }
        Object answer(JSONObject m) throws Exception {
            String type = m.getString("type"), title = m.getString("title");
            if ("prompt".equals(type)) checkPrompt(m);
            if (steps != null && cursor < steps.length()) {
                JSONObject s = steps.getJSONObject(cursor);
                if (type.equals(s.getString("type"))) {
                    if ("alert".equals(type) && alertKey(m).equals(s.optString("key"))) { cursor++; return true; }
                    if (title.equals(s.optString("title")) && "choose".equals(type)) {
                        int idx=uniqueIndex(s.getString("value"), m.getJSONArray("choices"));
                        cursor++; return idx;
                    }
                    if (title.equals(s.optString("title")) && "prompt".equals(type) && !m.optBoolean("retry")
                            && academicValue(title, s.getString("value"))) { cursor++; return s.getString("value"); }
                }
            } else if (steps == null) {
                if ("choose".equals(type)) {
                    if (!usedLegacyChoices.add(title)) throw changedChoices();
                    return selectedIndex(config,title,m.getJSONArray("choices"));
                }
                if ("alert".equals(type) && ("教务系统课表导入".equals(title) || "教务网页课表导入".equals(title))
                        && "好的，开始导入".equals(m.optString("confirm"))) return true;
            }
            if ("alert".equals(type) && m.has("reason"))
                throw new Failure(pageFailure(m.getString("reason")), m.optString("detail", "学校未返回课程，未更新课表"));
            throw changedChoices();
        }
        void finish() throws Exception {
            if (steps != null ? cursor != steps.length() : usedLegacyChoices.size() != choices(config).length()) throw changedChoices();
        }
    }

    static void requireConfirmedPage(JSONObject config) throws Exception {
        if (config.has("replayPage") && config.has("dialogTrace")) return;
        // An old API adapter may have already saved an explicit academic year and term.
        // Its choices must all still be requested and resolve by label; a legacy DOM page is never inferred.
        boolean year=false, term=false;
        JSONArray saved=choices(config);
        for(int i=0;i<saved.length();i++) {
            JSONObject s=saved.getJSONObject(i);
            String title=s.optString("title"), value=s.optString("value");
            if (!title.contains("学期") && !title.contains("学年")) continue;
            if (value.matches("(?s).*20[0-9]{2}.*")) year=true;
            if (title.contains("学期") && (value.matches("(?s).*(春|夏|秋|冬|[一二三上下12]学期|[-_][123]$).*")
                    || value.matches("[123]"))) term=true;
        }
        if (!year || !term) throw new Failure(Problem.REBIND, "旧绑定没有可核对的目标学期，请打开目标学期后重新绑定一次");
    }

    private static Failure changedChoices() {
        return new Failure(Problem.REBIND, "原先选择的教务选项已改变，请重新绑定后确认");
    }

    static String xitTermBody(String origin, String term, String mode) throws Failure {
        if (!XIT_ORIGIN.equals(origin) || term == null || !term.matches("20[0-9]{2}-20[0-9]{2}-[12]")
                || Integer.parseInt(term.substring(5, 9)) != Integer.parseInt(term.substring(0, 4)) + 1
                || mode == null || mode.length() > 128 || mode.chars().anyMatch(Character::isISOControl))
            throw new Failure(Problem.REBIND, "绑定的厦门工学院学期或网站无效，请重新绑定");
        try {
            return "xnxq01id=" + term + "&zc=" + (mode.isEmpty() ? "" :
                    "&kbjcmsid=" + URLEncoder.encode(mode, StandardCharsets.UTF_8.name()));
        } catch (java.io.UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
    }

    static boolean xitModeMatches(String boundMode, String returnedMode) {
        // The query includes the bound mode. Some XIT response pages omit the selector entirely,
        // so an empty echo is not evidence that the timetable mode changed.
        return boundMode == null || boundMode.isEmpty() || returnedMode == null || returnedMode.isEmpty()
                || boundMode.equals(returnedMode);
    }

    private CourseSyncReplay() {}
}
