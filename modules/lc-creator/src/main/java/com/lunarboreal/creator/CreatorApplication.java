package com.lunarboreal.creator;

import com.lunarboreal.api.service.CreatorBadgeService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;

import java.util.UUID;

record CreatorApplication(UUID playerId, String playerName, CreatorPlatform platform, String accountName,
                          String accountId, String homepage, Status status, long revision, long updatedAt,
                          String reviewNote, String reviewer, boolean needsNotice) {
    static final int MAX_ACCOUNT_NAME_LENGTH = 80;
    static final int MAX_ACCOUNT_ID_LENGTH = 80;
    static final int MAX_PREFIX_LENGTH = 32;

    enum Status { PENDING, APPROVED, REJECTED, WITHDRAWN, REVOKED }

    static CreatorApplication submit(CreatorApplication previous, long expectedRevision, UUID playerId,
                                     String playerName, CreatorPlatform platform, String accountName, String accountId,
                                     String homepage, long now) {
        long revision = previous == null ? 0 : previous.revision;
        if (revision != expectedRevision) throw problem("conflict");
        if (previous != null && (previous.status == Status.PENDING || previous.status == Status.APPROVED)) {
            throw problem("state");
        }
        return new CreatorApplication(playerId, playerName, platform,
                text(accountName, 1, MAX_ACCOUNT_NAME_LENGTH, "account"),
                text(accountId, 1, MAX_ACCOUNT_ID_LENGTH, "identifier"),
                platform.homepage(homepage), Status.PENDING, revision + 1, now, "", "", false);
    }

    CreatorApplication withdraw(long expectedRevision, long now) {
        checkRevision(expectedRevision);
        if (status != Status.PENDING) throw problem("state");
        return transition(Status.WITHDRAWN, "", "", false, now);
    }

    CreatorApplication review(long expectedRevision, Status target, String reason, String reviewer, long now) {
        checkRevision(expectedRevision);
        boolean pendingDecision = status == Status.PENDING && (target == Status.APPROVED || target == Status.REJECTED);
        if (!pendingDecision && !(status == Status.APPROVED && target == Status.REVOKED)) throw problem("state");
        return transition(target, text(reason, 0, 240, "reason"), reviewer, true, now);
    }

    private void checkRevision(long expectedRevision) {
        if (revision != expectedRevision) throw problem("conflict");
    }

    private CreatorApplication transition(Status target, String reason, String by, boolean notify, long now) {
        return new CreatorApplication(playerId, playerName, platform, accountName, accountId, homepage,
                target, revision + 1, now, reason, by, notify);
    }

    CreatorApplication noticeDelivered(long notifiedRevision) {
        if (revision != notifiedRevision || !needsNotice) return this;
        return new CreatorApplication(playerId, playerName, platform, accountName, accountId, homepage,
                status, revision, updatedAt, reviewNote, reviewer, false);
    }

    Component badge(String prefix, String platformName, boolean interactive) {
        if (status != Status.APPROVED) return Component.empty();
        var badge = Component.text(prefix, CreatorBadgeService.COLOR);
        if (!interactive) return badge;
        Component profile = Component.text(platformName)
                .append(Component.newline()).append(Component.text(accountName))
                .append(Component.newline()).append(Component.text("ID: " + accountId));
        return badge.hoverEvent(HoverEvent.showText(profile)).clickEvent(ClickEvent.openUrl(homepage));
    }

    static String prefix(String input) {
        String value = text(input, 1, MAX_PREFIX_LENGTH, "prefix");
        if (value.indexOf('<') >= 0 || value.indexOf('>') >= 0 || value.indexOf('&') >= 0) throw problem("prefix");
        return value;
    }

    static String text(String input, int min, int max, String error) {
        String value = input == null ? "" : input.strip();
        if (value.length() < min || value.length() > max
                || value.codePoints().anyMatch(c -> Character.isISOControl(c) || c == '\u00a7')) {
            throw problem(error);
        }
        return value;
    }

    static IllegalArgumentException problem(String key) {
        return new IllegalArgumentException(key);
    }
}
