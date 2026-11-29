package com.lunarboreal.creator;

import com.lunarboreal.api.service.CreatorBadgeService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.lunarboreal.creator.CreatorApplication.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class CreatorApplicationTest {
    private static final UUID PLAYER = UUID.fromString("f96e83f1-f6c2-47fe-8c45-86ec92c03680");
    private static final String PROFILE = "https://space.bilibili.com/123";

    @Test
    void allowsOnlyLinksFromTheSelectedPlatform() {
        assertEquals(PROFILE, CreatorPlatform.BILIBILI.homepage(PROFILE));
        assertEquals("https://www.douyin.com/user/MS4wLjABAAAA",
                CreatorPlatform.DOUYIN.homepage("https://www.douyin.com/user/MS4wLjABAAAA"));
        assertEquals("https://xhslink.com/m/ABC123",
                CreatorPlatform.XIAOHONGSHU.homepage("复制此链接： https://xhslink.com/m/ABC123，打开小红书"));
        assertEquals("https://weixin.qq.com/sph/ABC123",
                CreatorPlatform.WECHAT_CHANNELS.homepage("https://weixin.qq.com/sph/ABC123"));
        assertThrows(IllegalArgumentException.class, () -> CreatorPlatform.DOUYIN.homepage(PROFILE));
        assertThrows(IllegalArgumentException.class, () -> CreatorPlatform.BILIBILI.homepage(
                "https://space.bilibili.com.example.net/123"));
        assertThrows(IllegalArgumentException.class, () -> CreatorPlatform.BILIBILI.homepage(
                "https://example.net@space.bilibili.com/123"));
        assertThrows(IllegalArgumentException.class, () -> CreatorPlatform.BILIBILI.homepage(
                "https://www.bilibili.com/video/BV1234"));
        assertThrows(IllegalArgumentException.class, () -> CreatorPlatform.BILIBILI.homepage(
                PROFILE + " https://example.net/123"));
    }

    @Test
    void exposesTheReviewedProfileUntilTheVerificationIsRevoked() {
        var pending = application();
        assertEquals(Component.empty(), pending.badge("[Creator]", "Bilibili", true));

        var approved = pending.review(pending.revision(), APPROVED, "", "owner", 2);
        var plain = approved.badge("[Creator]", "Bilibili", false);
        assertEquals(Component.text("[Creator]", CreatorBadgeService.COLOR), plain);
        var interactive = approved.badge("[Creator]", "Bilibili", true);
        assertEquals(ClickEvent.openUrl(PROFILE), interactive.clickEvent());
        assertEquals(HoverEvent.showText(Component.text("Bilibili").append(Component.newline())
                .append(Component.text("Artist")).append(Component.newline()).append(Component.text("ID: 123"))),
                interactive.hoverEvent());

        assertEquals("conflict", assertThrows(IllegalArgumentException.class,
                () -> approved.review(pending.revision(), REVOKED, "", "owner", 3)).getMessage());
        var revoked = approved.review(approved.revision(), REVOKED, "", "owner", 3);
        assertEquals(Component.empty(), revoked.badge("[Creator]", "Bilibili", true));
        assertTrue(revoked.needsNotice());
        assertTrue(revoked.noticeDelivered(approved.revision()).needsNotice());
        assertFalse(revoked.noticeDelivered(revoked.revision()).needsNotice());
    }

    @Test
    void withdrawnApplicationsCanBeResubmittedAndObsoleteButtonsCannotOverwriteThem() {
        var pending = application();
        var withdrawn = pending.withdraw(pending.revision(), 2);
        var replacement = CreatorApplication.submit(withdrawn, withdrawn.revision(), PLAYER, "Player",
                CreatorPlatform.BILIBILI, "New Name", "123", PROFILE, 3);
        assertEquals(PENDING, replacement.status());
        assertEquals(3, replacement.revision());
        assertEquals("New Name", replacement.accountName());
        assertEquals("conflict", assertThrows(IllegalArgumentException.class,
                () -> replacement.withdraw(pending.revision(), 4)).getMessage());
    }

    static CreatorApplication application() {
        return CreatorApplication.submit(null, 0, PLAYER, "Player", CreatorPlatform.BILIBILI,
                " Artist ", "123", PROFILE, 1);
    }
}
