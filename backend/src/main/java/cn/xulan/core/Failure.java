package cn.xulan.core;

public class Failure extends RuntimeException {
    public final int status;
    public final String code;

    public Failure(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }
    public static Failure bad(String message) {
        return new Failure(400, "INVALID_INPUT", message);
    }
    public static Failure conflict(String code, String message) {
        return new Failure(409, code, message);
    }
    public static Failure stale() {
        return conflict("STALE_SNAPSHOT", "内容已变化，请查看最新版本并重新确认");
    }
    public static Failure forbidden() {
        return new Failure(403, "ACCESS_DENIED", "暂无访问权限，请联系负责人");
    }
    public static Failure missing() {
        return new Failure(404, "NOT_FOUND", "记录不存在或当前不可见");
    }
    public static Failure login() {
        return new Failure(401, "LOGIN_REQUIRED", "登录已过期，请重新登录");
    }
    public static void check(boolean ok, String message) {
        if (!ok) throw bad(message);
    }
    public static void allow(boolean ok) {
        if (!ok) throw forbidden();
    }
    public static void changed(int count) {
        if (count != 1) throw stale();
    }
    public static String required(String value, int length, String field) {
        check(value != null && !value.isBlank(), "请填写" + field);
        return limited(value.strip(), length, field);
    }
    public static String limited(String value, int length, String field) {
        if (value == null) return "";
        check(value.length() <= length, field + "过长，最多 " + length + " 个字符");
        return value.strip();
    }
}
