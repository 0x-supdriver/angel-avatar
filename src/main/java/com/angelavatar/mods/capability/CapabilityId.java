package com.angelavatar.mods.capability;

/**
 * 能力 ID 码段编解码工具。
 *
 * <p>使用 8 位码段（存储在 int 低 8 位）：高 4 位标识能力子模块号（0x0–0xF），低 4 位标识模块内能力序号（0x0–0xF）。
 */
public final class CapabilityId {

    public static final int INVALID = 0x00;

    public static final int MODULE_CORE = 0x0;
    public static final int MODULE_LOCOMOTION = 0x1;
    public static final int MODULE_HEAD = 0x2;
    public static final int MODULE_INTERACTION = 0x3;
    public static final int MODULE_INVENTORY = 0x4;
    public static final int MODULE_SOCIAL = 0x5;
    public static final int MODULE_WORLD = 0x6;
    public static final int MODULE_PRESET = 0x7;
    public static final int MODULE_COMPAT = 0x8;
    public static final int MODULE_SURVIVAL = 0x9;
    public static final int MODULE_DEBUG = 0xF;

    private CapabilityId() {
    }

    /** 合成能力 ID：(moduleId << 4) | (localSeq & 0x0F)。 */
    public static int encode(int moduleId, int localSeq) {
        if (moduleId < 0 || moduleId > 0x0F) {
            throw new IllegalArgumentException("moduleId 超出 4 位范围 [0x0, 0xF]: " + moduleId);
        }
        if (localSeq < 0 || localSeq > 0x0F) {
            throw new IllegalArgumentException("localSeq 超出 4 位范围 [0x0, 0xF]: " + localSeq);
        }
        return (moduleId << 4) | (localSeq & 0x0F);
    }

    /** 提取高 4 位子模块号。 */
    public static int moduleId(int capabilityId) {
        return (capabilityId >> 4) & 0x0F;
    }

    /** 提取低 4 位模块内序号。 */
    public static int localSeq(int capabilityId) {
        return capabilityId & 0x0F;
    }

    /** 格式化为两位十六进制字符串，例如 0x10。 */
    public static String formatHex(int capabilityId) {
        return String.format("0x%02X", capabilityId & 0xFF);
    }
}
