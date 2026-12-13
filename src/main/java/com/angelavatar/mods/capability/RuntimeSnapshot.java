package com.angelavatar.mods.capability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 从运行和等待队列构建可覆盖快照，不读取完成记录。 */
final class RuntimeSnapshot {
    private RuntimeSnapshot() {}

    static Map<String, Object> export(RuntimeContext runtime, CapabilityRegistry registry, long currentTick) {
        var runningTasks = runtime.currentTasks();
        var waitingTasks = runtime.taskQueue();
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("tick", currentTick);

        List<Map<String, Object>> running = new ArrayList<>(runningTasks.size());
        for (Task task : runningTasks) {
            if (registry.findById(task.capabilityId()).map(Capability::channel).orElse(null) == CapabilityChannel.IDLE) continue;
            running.add(compactTaskSummary(task, registry));
        }
        state.put("running", running);

        List<Map<String, Object>> queued = new ArrayList<>(waitingTasks.size());
        for (Task task : waitingTasks) {
            queued.add(compactTaskSummary(task, registry));
        }
        state.put("queued", queued);

        return state;
    }

    private static Map<String, Object> compactTaskSummary(Task task, CapabilityRegistry registry) {
        Map<String, Object> item = new LinkedHashMap<>();
        String actionName = registry.findById(task.capabilityId())
                .map(Capability::name)
                .orElse(CapabilityId.formatHex(task.capabilityId()));
        item.put("action", actionName);
        item.put("task_id", task.uuid().toString());
        if (task.targetUuid() != null) item.put("target_uuid", task.targetUuid().toString());
        if (task.state() == Task.State.SUSPEND) item.put("suspended", true);
        return item;
    }

}
