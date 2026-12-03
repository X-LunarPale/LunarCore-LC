package com.lunarboreal.qqauth.binding;

import com.lunarboreal.qqauth.safety.AccountSafety;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class AccountSafetyTest {
    @TempDir Path temp;
    private BindingTestDatabase database;
    private BindingRepository repository;
    private BindingService bindings;
    private AccountSafety safety;
    private Binding alice;
    private final MutableClock clock = new MutableClock();

    @BeforeEach void setup() throws Exception {
        database = new BindingTestDatabase(temp.resolve("safety.db"));
        repository = new BindingRepository(database);
        repository.initialize();
        bindings = new BindingService(repository, BindingSettings::defaults, (name, generation, password) -> true);
        alice = new Binding(UUID.randomUUID(), "Alice", "owner", "group", 123);
        assertTrue(repository.bind(alice, 1));
        safety = create();
    }

    private AccountSafety create() throws Exception {
        AccountSafety service = new AccountSafety(database, bindings, Duration.ofSeconds(30), 3, clock);
        service.initialize();
        return service;
    }

    @Test void freezePersistsAndBlocksNameBasedUuidBypasses() throws Exception {
        safety.freeze(alice, "QQ:owner");
        assertTrue(safety.blocked(alice.uuid(), "Alice"));
        assertTrue(safety.blocked(UUID.randomUUID(), "aLiCe"));
        assertFalse(safety.blocked(UUID.randomUUID(), "Bob"));
        var reloaded = create();
        var entry = reloaded.entry(alice.uuid(), "Alice").orElseThrow();
        assertEquals(AccountSafety.State.FROZEN, entry.state());
        assertEquals("QQ:owner", entry.source());
        assertEquals(clock.millis(), entry.frozenAt());
        assertTrue(reloaded.issueCode(alice.uuid(), "Alice").isEmpty());
    }

    @Test void unfreezeStillBlocksUntilOwnOneUseCodeIsRedeemed() throws Exception {
        safety.freeze(alice, "QQ:owner");
        assertTrue(safety.beginRecovery(alice, "QQ:owner"));
        assertTrue(safety.blocked(alice.uuid(), "Alice"));
        var code = safety.issueCode(alice.uuid(), "Alice").orElseThrow();
        assertTrue(code.value().matches("[0-9]{8}"));
        clock.time += 1000;
        assertEquals(code, safety.issueCode(alice.uuid(), "Alice").orElseThrow());
        assertEquals(AccountSafety.Recovery.NOT_BOUND, safety.recover("wrong-group", "owner", code.value()));
        assertEquals(AccountSafety.Recovery.NOT_BOUND, safety.recover("group", "intruder", code.value()));
        assertEquals(AccountSafety.Recovery.SUCCESS, safety.recover("group", "owner", code.value()));
        assertFalse(safety.blocked(alice.uuid(), "Alice"));
        assertFalse(create().blocked(alice.uuid(), "Alice"));
        assertEquals(AccountSafety.Recovery.INVALID_CODE, safety.recover("group", "owner", code.value()));
    }

    @Test void attemptLimitCannotBeResetByReconnectAndExpiryKeepsAdmissionClosed() throws Exception {
        safety.freeze(alice, "QQ:owner");
        safety.beginRecovery(alice, "QQ:owner");
        var code = safety.issueCode(alice.uuid(), "Alice").orElseThrow();
        String wrong = code.value().equals("00000000") ? "11111111" : "00000000";
        assertEquals(AccountSafety.Recovery.INVALID_CODE, safety.recover("group", "owner", wrong));
        assertEquals(AccountSafety.Recovery.INVALID_CODE, safety.recover("group", "owner", wrong));
        assertEquals(AccountSafety.Recovery.TOO_MANY_ATTEMPTS, safety.recover("group", "owner", wrong));
        assertTrue(safety.issueCode(alice.uuid(), "Alice").isEmpty());
        assertEquals(AccountSafety.Recovery.TOO_MANY_ATTEMPTS, safety.recover("group", "owner", code.value()));
        clock.time += 30_000;
        assertEquals(AccountSafety.Recovery.INVALID_CODE, safety.recover("group", "owner", code.value()));
        assertTrue(safety.blocked(alice.uuid(), "Alice"));
        var renewed = safety.issueCode(alice.uuid(), "Alice").orElseThrow();
        assertTrue(renewed.expiresAt() > code.expiresAt());
        assertEquals(AccountSafety.Recovery.SUCCESS, safety.recover("group", "owner", renewed.value()));
    }

    @Test void restartDropsPendingCodesButRetainsVerificationRequirement() throws Exception {
        safety.freeze(alice, "QQ:owner");
        safety.beginRecovery(alice, "QQ:owner");
        var oldCode = safety.issueCode(alice.uuid(), "Alice").orElseThrow();
        safety = create();
        assertTrue(safety.blocked(alice.uuid(), "Alice"));
        assertEquals(AccountSafety.Recovery.INVALID_CODE, safety.recover("group", "owner", oldCode.value()));
        assertTrue(safety.issueCode(alice.uuid(), "Alice").isPresent());
    }

    @Test void changedBindingCannotRedeemAnOldRecoveryCode() throws Exception {
        safety.freeze(alice, "QQ:owner");
        safety.beginRecovery(alice, "QQ:owner");
        var code = safety.issueCode(alice.uuid(), "Alice").orElseThrow();
        assertTrue(repository.unbind(alice.uuid()));
        Binding next = new Binding(alice.uuid(), alice.playerName(), "next-owner", "group", 456);
        assertTrue(repository.bind(next, 1));
        assertEquals(AccountSafety.Recovery.NOT_BOUND, safety.recover("group", "owner", code.value()));
        assertEquals(AccountSafety.Recovery.INVALID_CODE, safety.recover("group", "next-owner", code.value()));
        assertTrue(safety.blocked(alice.uuid(), "Alice"));
        assertThrows(IllegalStateException.class, () -> safety.beginRecovery(alice, "QQ:owner"));
    }

    @Test void refreezeInvalidatesIssuedRecoveryAndUnboundAccountsAreNeverMutated() throws Exception {
        assertFalse(safety.beginRecovery(alice, "QQ:owner"));
        safety.freeze(alice, "QQ:owner");
        safety.beginRecovery(alice, "QQ:owner");
        var code = safety.issueCode(alice.uuid(), "Alice").orElseThrow();
        safety.freeze(alice, "QQ:owner");
        assertEquals(AccountSafety.State.FROZEN, safety.entry(alice.uuid(), "Alice").orElseThrow().state());
        assertEquals(AccountSafety.Recovery.INVALID_CODE, safety.recover("group", "owner", code.value()));
        assertTrue(safety.issueCode(alice.uuid(), "Alice").isEmpty());
        Binding stranger = new Binding(UUID.randomUUID(), "Other", "owner", "group", 123);
        assertThrows(IllegalStateException.class, () -> safety.freeze(stranger, "QQ:owner"));
    }

    @Test void simultaneousRedemptionOnlySucceedsOnce() throws Exception {
        safety.freeze(alice, "QQ:owner");
        safety.beginRecovery(alice, "QQ:owner");
        String code = safety.issueCode(alice.uuid(), "Alice").orElseThrow().value();
        var one = CompletableFuture.supplyAsync(() -> redeem(code));
        var two = CompletableFuture.supplyAsync(() -> redeem(code));
        int successes = (one.get() == AccountSafety.Recovery.SUCCESS ? 1 : 0)
                + (two.get() == AccountSafety.Recovery.SUCCESS ? 1 : 0);
        assertEquals(1, successes);
    }

    private AccountSafety.Recovery redeem(String code) {
        try { return safety.recover("group", "owner", code); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }

    private static final class MutableClock extends Clock {
        long time = 1_800_000_000_000L;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(time); }
        @Override public long millis() { return time; }
    }
}
