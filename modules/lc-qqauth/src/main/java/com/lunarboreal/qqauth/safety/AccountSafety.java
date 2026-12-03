package com.lunarboreal.qqauth.safety;

import com.lunarboreal.api.database.Database;
import com.lunarboreal.qqauth.binding.Binding;
import com.lunarboreal.qqauth.binding.BindingService;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Persistent admission state; recovery codes exist only in memory and are shown in-game. */
public final class AccountSafety {
    public enum State { FROZEN, VERIFYING }
    public record Entry(UUID uuid, String name, State state, long frozenAt, long updatedAt, String source) {}
    public record Code(String value, long expiresAt) {}
    public enum Recovery { SUCCESS, INVALID_CODE, NOT_BOUND, TOO_MANY_ATTEMPTS }
    private record Pending(Binding binding, Code code, int attempts) {}

    private final Database database;
    private final BindingService bindings;
    private final String table;
    private final Clock clock;
    private final Duration ttl;
    private final int maxAttempts;
    private final SecureRandom random = new SecureRandom();
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final Map<String, Entry> byName = new ConcurrentHashMap<>();
    private final Map<UUID, Pending> pending = new HashMap<>();

    public AccountSafety(Database database, BindingService bindings, Duration ttl, int maxAttempts) {
        this(database, bindings, ttl, maxAttempts, Clock.systemUTC());
    }

    public AccountSafety(Database database, BindingService bindings, Duration ttl, int maxAttempts, Clock clock) {
        this.database = Objects.requireNonNull(database);
        this.bindings = Objects.requireNonNull(bindings);
        this.clock = Objects.requireNonNull(clock);
        if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofHours(1)) > 0 || maxAttempts < 1 || maxAttempts > 20)
            throw new IllegalArgumentException("Invalid account recovery policy");
        this.ttl = ttl;
        this.maxAttempts = maxAttempts;
        table = database.table("qqauth_safety");
    }

    public void initialize() throws SQLException {
        database.update("CREATE TABLE IF NOT EXISTS " + table + " (uuid VARCHAR(36) PRIMARY KEY, player_name VARCHAR(16) NOT NULL,"
                + " state VARCHAR(16) NOT NULL, frozen_at BIGINT NOT NULL, updated_at BIGINT NOT NULL, source VARCHAR(255) NOT NULL)");
        for (Entry entry : database.query("SELECT * FROM " + table, rs -> new Entry(UUID.fromString(rs.getString("uuid")),
                rs.getString("player_name"), State.valueOf(rs.getString("state")), rs.getLong("frozen_at"),
                rs.getLong("updated_at"), rs.getString("source")))) cache(entry);
    }

    public Optional<Entry> entry(UUID uuid, String name) {
        Entry entry = entries.get(uuid);
        return Optional.ofNullable(entry == null ? byName.get(key(name)) : entry);
    }

    public boolean blocked(UUID uuid, String name) { return entry(uuid, name).isPresent(); }

    public synchronized Entry freeze(Binding binding, String source) throws SQLException {
        requireBinding(binding);
        Entry old = entries.get(binding.uuid());
        long now = clock.millis();
        Entry next = new Entry(binding.uuid(), binding.playerName(), State.FROZEN,
                old == null ? now : old.frozenAt(), now, source);
        store(next);
        pending.remove(binding.uuid());
        bindings.cancel(binding.uuid());
        return next;
    }

    public synchronized boolean beginRecovery(Binding binding, String source) throws SQLException {
        requireBinding(binding);
        Entry old = entries.get(binding.uuid());
        if (old == null) return false;
        if (old.state() == State.VERIFYING) return true;
        store(new Entry(old.uuid(), binding.playerName(), State.VERIFYING, old.frozenAt(), clock.millis(), source));
        pending.remove(binding.uuid());
        return true;
    }

    public synchronized Optional<Code> issueCode(UUID uuid, String name) throws SQLException {
        Entry entry = entry(uuid, name).orElse(null);
        if (entry == null || entry.state() != State.VERIFYING) return Optional.empty();
        Binding binding = bindings.find(entry.uuid()).orElse(null);
        if (binding == null || !binding.playerName().equalsIgnoreCase(name)) return Optional.empty();
        Pending previous = pending.get(binding.uuid());
        long now = clock.millis();
        pending.values().removeIf(value -> value.code().expiresAt() <= now);
        // Reconnecting does not refresh the lifetime or reset the attempt budget.
        if (previous != null && previous.code().expiresAt() > now && previous.binding().equals(binding))
            return previous.attempts() >= maxAttempts ? Optional.empty() : Optional.of(previous.code());
        String code = "";
        for (int attempt = 0; attempt < 128; attempt++) {
            String candidate = String.format(Locale.ROOT, "%08d", random.nextInt(100_000_000));
            if (pending.values().stream().noneMatch(value -> value.code().value().equals(candidate))) { code = candidate; break; }
        }
        if (code.isEmpty()) throw new IllegalStateException("Recovery code capacity reached");
        Code issued = new Code(code, now + ttl.toMillis());
        pending.put(binding.uuid(), new Pending(binding, issued, 0));
        return Optional.of(issued);
    }

    public synchronized Recovery recover(String group, String sender, String code) throws SQLException {
        List<Binding> owned = bindings.repository().findAllByQq(group, sender);
        if (owned.isEmpty()) return Recovery.NOT_BOUND;
        long now = clock.millis();
        pending.values().removeIf(value -> value.code().expiresAt() <= now);
        List<Pending> candidates = new ArrayList<>();
        boolean exhausted = false;
        for (Binding binding : owned) {
            Pending value = pending.get(binding.uuid());
            if (value == null || value.code().expiresAt() <= now || !value.binding().equals(binding)) continue;
            if (value.attempts() >= maxAttempts) { exhausted = true; continue; }
            candidates.add(value);
            if (MessageDigest.isEqual(value.code().value().getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    code.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                Entry entry = entries.get(binding.uuid());
                if (entry == null || entry.state() != State.VERIFYING) return Recovery.INVALID_CODE;
                database.update("DELETE FROM " + table + " WHERE uuid=?", binding.uuid().toString());
                entries.remove(binding.uuid());
                byName.remove(key(entry.name()), entry);
                pending.remove(binding.uuid());
                return Recovery.SUCCESS;
            }
        }
        for (Pending value : candidates) {
            int attempts = value.attempts() + 1;
            pending.put(value.binding().uuid(), new Pending(value.binding(), value.code(), attempts));
            exhausted |= attempts >= maxAttempts;
        }
        return exhausted ? Recovery.TOO_MANY_ATTEMPTS : Recovery.INVALID_CODE;
    }

    private void requireBinding(Binding binding) throws SQLException {
        if (!bindings.find(binding.uuid()).filter(binding::equals).isPresent())
            throw new IllegalStateException("Binding changed");
    }

    private void store(Entry entry) throws SQLException {
        database.transaction(connection -> {
            int changed = database.update("UPDATE " + table + " SET player_name=?,state=?,frozen_at=?,updated_at=?,source=? WHERE uuid=?",
                    entry.name(), entry.state().name(), entry.frozenAt(), entry.updatedAt(), entry.source(), entry.uuid().toString());
            if (changed == 0 && database.queryOne("SELECT uuid FROM " + table + " WHERE uuid=?",
                    rs -> rs.getString("uuid"), entry.uuid().toString()).isEmpty())
                database.update("INSERT INTO " + table + " (uuid,player_name,state,frozen_at,updated_at,source) VALUES (?,?,?,?,?,?)",
                        entry.uuid().toString(), entry.name(), entry.state().name(), entry.frozenAt(), entry.updatedAt(), entry.source());
            return null;
        });
        cache(entry);
    }

    private void cache(Entry entry) {
        Entry old = entries.put(entry.uuid(), entry);
        if (old != null) byName.remove(key(old.name()), old);
        byName.put(key(entry.name()), entry);
    }

    private static String key(String name) { return name == null ? "" : name.toLowerCase(Locale.ROOT); }
}
