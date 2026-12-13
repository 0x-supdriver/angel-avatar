package com.angelavatar.mods.capability;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;

/**
 * 能力触发或控制操作的统一返回结构。
 */
public record CapabilityResult(
        Status status,
        UUID taskUuid,
        String message,
        Map<String, Object> data
) {
    public enum Status {
        ACCEPTED,
        SUCCESS,
        REJECTED,
        FAILED,
        CANCELLED
    }

    public CapabilityResult {
        message = message == null ? "" : message;
        data = data == null ? Map.of() : Collections.unmodifiableMap(new java.util.LinkedHashMap<>(data));
    }

    public boolean isOk() {
        return status == Status.ACCEPTED || status == Status.SUCCESS;
    }

    public static CapabilityResult accepted(UUID taskUuid, String message) {
        return new CapabilityResult(Status.ACCEPTED, taskUuid, message, Map.of());
    }

    public static CapabilityResult success(String message) {
        return new CapabilityResult(Status.SUCCESS, null, message, Map.of());
    }

    public static CapabilityResult success(String message, Map<String, Object> data) {
        return new CapabilityResult(Status.SUCCESS, null, message, data);
    }

    public static CapabilityResult rejected(String message) {
        return new CapabilityResult(Status.REJECTED, null, message, Map.of());
    }

    public static CapabilityResult failed(String message) {
        return new CapabilityResult(Status.FAILED, null, message, Map.of());
    }

    public static CapabilityResult failed(String message, Map<String, Object> data) {
        return new CapabilityResult(Status.FAILED, null, message, data);
    }

    public static CapabilityResult cancelled(UUID taskUuid, String message) {
        return new CapabilityResult(Status.CANCELLED, taskUuid, message, Map.of());
    }
}
