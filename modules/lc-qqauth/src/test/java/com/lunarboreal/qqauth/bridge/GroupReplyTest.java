package com.lunarboreal.qqauth.bridge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GroupReplyTest {
    @Test void dynamicTextCannotCreateMarkdownLinksOrAdditionalLines() {
        assertEquals("\\*封禁\\* \\[详情\\]\\(https://example\\.com\\) \\# 伪造",
                GroupReply.escape("*封禁* [详情](https://example.com)\n# 伪造"));
        assertEquals("🌙 **Test\\_Server**\n\n**账号状态**\n", GroupReply.heading("Test_Server", "账号状态"));
        assertEquals("`Player_Name`", GroupReply.code("Player_Name"));
        assertEquals("`` `Realm` ``", GroupReply.code("`Realm`"));
    }

    @Test void durationRemainsReadableForShortAndLongBans() {
        assertEquals("0 秒", GroupReply.duration(-1));
        assertEquals("59 秒", GroupReply.duration(59_000));
        assertEquals("1 分钟 30 秒", GroupReply.duration(90_000));
        assertEquals("1 天 2 小时 3 分钟 4 秒", GroupReply.duration(93_784_000));
    }
}
