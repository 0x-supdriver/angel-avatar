package com.angelavatar.mods.bridge;

import java.util.Map;
import com.angelavatar.mods.capability.Task;

/** 保留批次原始位置，格式错误也能独立返回拒绝结果。 */
public record IncomingTask(String action, Map<String, Object> args, Task.Source source, String error) {}
