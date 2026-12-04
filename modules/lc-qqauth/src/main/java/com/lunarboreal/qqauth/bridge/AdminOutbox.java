package com.lunarboreal.qqauth.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lunarboreal.api.database.Database;

import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Notifications survive a bot outage or a game-server restart until explicitly acknowledged. */
public final class AdminOutbox {
    private final Database database;
    private final String table;

    public AdminOutbox(Database database) {
        this.database = database;
        table = database.table("qqauth_admin_events");
    }

    public void initialize() throws SQLException {
        database.update("CREATE TABLE IF NOT EXISTS " + table
                + " (id VARCHAR(36) PRIMARY KEY, event_type VARCHAR(40) NOT NULL,"
                + " payload TEXT NOT NULL, created_at BIGINT NOT NULL)");
    }

    public String publish(String type, JsonObject data) throws SQLException {
        if (!List.of("punishment", "report_created", "report_closed").contains(type))
            throw new IllegalArgumentException("Unsupported admin notification");
        String id = UUID.randomUUID().toString();
        database.update("INSERT INTO " + table + " (id,event_type,payload,created_at) VALUES (?,?,?,?)",
                id, type, data.toString(), System.currentTimeMillis());
        return id;
    }

    public List<JsonObject> pending() throws SQLException {
        return database.query("SELECT id,event_type,payload,created_at FROM " + table
                + " ORDER BY created_at,id LIMIT 20", row -> {
            JsonObject event = new JsonObject();
            event.addProperty("id", row.getString("id"));
            event.addProperty("type", row.getString("event_type"));
            event.addProperty("created_at", row.getLong("created_at"));
            event.add("data", JsonParser.parseString(row.getString("payload")).getAsJsonObject());
            return event;
        });
    }

    public void acknowledge(Collection<String> ids) throws SQLException {
        if (ids.size() > 100) throw new IllegalArgumentException("Too many acknowledgments");
        database.transaction(connection -> {
            try (var statement = connection.prepareStatement("DELETE FROM " + table + " WHERE id=?")) {
                for (String id : ids) {
                    UUID.fromString(id);
                    statement.setString(1, id);
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            return null;
        });
    }
}
