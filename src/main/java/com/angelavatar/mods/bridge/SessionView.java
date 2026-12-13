package com.angelavatar.mods.bridge;

public record SessionView(String playerId, com.angelavatar.mods.config.ModelEntry.Mode mode, SessionState state, long generation, String lastError) {}
