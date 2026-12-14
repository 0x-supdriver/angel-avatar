package com.angelavatar.mods.capability.modules;

/** 每次挖掘独立累计原版每 tick 的贡献。换方块后不得继承上一块的裂纹。 */
final class MiningProgress {
    private Object block;
    private float progress;

    float advance(Object currentBlock, float destroyProgress) {
        if (block != currentBlock) {
            block = currentBlock;
            progress = 0;
        }
        if (destroyProgress > 0) progress += destroyProgress;
        return progress;
    }
}
