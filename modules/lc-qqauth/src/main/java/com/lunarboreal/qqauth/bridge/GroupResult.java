package com.lunarboreal.qqauth.bridge;

public record GroupResult(boolean handled, String reply, GroupReply.Template template) {
    public GroupResult {
        reply = handled && reply != null ? reply : "";
        if (!handled) template = null;
    }
    public GroupResult(boolean handled, String reply) { this(handled, reply, null); }
    public static GroupResult ignored() { return new GroupResult(false, ""); }
    public static GroupResult reply(String text) { return new GroupResult(true, text); }
    public static GroupResult reply(GroupReply.Template template) {
        return new GroupResult(true, template.fallback(), template);
    }
}
