package com.angelavatar.mods.bridge;

public record IncomingTask(String action, java.util.Map<String, Object> args, long startTime, long endTime) {}
