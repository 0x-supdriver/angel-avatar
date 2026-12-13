package com.angelavatar.mods.bridge;

public interface SessionListener {
    void onOnline(SessionView session);
    void onOffline(SessionView session);
    default void onTaskAck(SessionView session, String taskId) {}
}
