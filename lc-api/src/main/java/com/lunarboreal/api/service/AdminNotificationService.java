package com.lunarboreal.api.service;

import java.util.Map;

/**
 * Queues an administrative event for delivery by an available integration.
 * Implementations must accept calls from the server thread and worker threads.
 */
public interface AdminNotificationService {
    void publish(String type, Map<String, Object> data);
}
