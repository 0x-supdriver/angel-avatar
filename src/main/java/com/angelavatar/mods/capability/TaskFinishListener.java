package com.angelavatar.mods.capability;

import java.util.Map;

/** 每个非待机终态回调一次。网络重试由调用方独立管理。 */
@FunctionalInterface
public interface TaskFinishListener {
    void onTaskFinished(String playerId, CompletedTask completedTask, Map<String, Object> eventData);
}
