package com.angelavatar.mods.capability;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 能力参数 Schema 定义与校验工具。
 */
public record ParamSchema(
        String name,
        ParamType type,
        boolean required,
        Object defaultValue,
        String constraints
) {
    public enum ParamType {
        INT,
        FLOAT,
        BOOL,
        STRING,
        VEC3,
        ENUM
    }

    /**
     * 通用调度参数：不属于任何能力自身的参数表，但允许出现在下发参数中，
     * 统一在此做类型/范围校验（N19）。
     */
    public static final Set<String> SCHEDULER_KEYS = Set.of(
            "queue", "preempt", "start_time", "end_time", "timeout_ticks"
    );

    /** 未声明 {@code len:} 的 STRING 参数兜底上限（按 Unicode code point 计）。 */
    public static final int DEFAULT_STRING_MAX_LEN = 1024;

    /** 调度时间窗最大前瞻：1 小时 = 72000 tick。 */
    public static final long MAX_SCHEDULE_AHEAD_TICKS = 72000L;

    /** 单任务超时上限：1 小时 = 72000 tick。 */
    public static final long MAX_TIMEOUT_TICKS = 72000L;

    public static ParamSchema required(String name, ParamType type) {
        return new ParamSchema(name, type, true, null, "");
    }

    public static ParamSchema required(String name, ParamType type, String constraints) {
        return new ParamSchema(name, type, true, null, constraints == null ? "" : constraints);
    }

    public static ParamSchema optional(String name, ParamType type, Object defaultValue) {
        return new ParamSchema(name, type, false, defaultValue, "");
    }

    public static ParamSchema optional(String name, ParamType type, Object defaultValue, String constraints) {
        return new ParamSchema(name, type, false, defaultValue, constraints == null ? "" : constraints);
    }

    /**
     * 导出为面向 LLM 的紧凑 JSON Schema 属性对象（省略冗余字段，控制 token）。
     */
    public Map<String, Object> toJsonSchema() {
        Map<String, Object> prop = new LinkedHashMap<>();
        prop.put("type", switch (type) {
            case INT -> "integer";
            case FLOAT -> "number";
            case BOOL -> "boolean";
            case STRING, ENUM -> "string";
            case VEC3 -> "array";
        });
        if (type == ParamType.VEC3) {
            prop.put("items", Map.of("type", "number"));
            prop.put("minItems", 3);
            prop.put("maxItems", 3);
        }
        if (type == ParamType.STRING) {
            int[] len = parseLen(constraints);
            prop.put("minLength", len != null ? len[0] : 0);
            prop.put("maxLength", len != null ? len[1] : DEFAULT_STRING_MAX_LEN);
        }
        if (constraints != null && !constraints.isBlank()) {
            if (type == ParamType.ENUM && constraints.contains("|")) {
                List<String> enumValues = Arrays.stream(constraints.split("\\|"))
                        .map(s -> s.trim().toLowerCase(Locale.ROOT))
                        .toList();
                prop.put("enum", enumValues);
            } else if ((type == ParamType.INT || type == ParamType.FLOAT) && constraints.contains("..")) {
                String[] bounds = constraints.split("\\.\\.", 2);
                if (!bounds[0].isBlank() && parseBound(bounds[0].trim()) instanceof Number lower) {
                    prop.put("minimum", lower);
                }
                if (!bounds[1].isBlank() && parseBound(bounds[1].trim()) instanceof Number upper) {
                    prop.put("maximum", upper);
                }
            }
        }
        if (!required && defaultValue != null && !(defaultValue instanceof String s && s.isEmpty())) {
            prop.put("default", defaultValue);
        }
        return prop;
    }

    private Number parseBound(String raw) {
        try {
            return type == ParamType.INT ? Integer.parseInt(raw) : Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            // constraints 字段也可能被写成人话描述（而非机读约束），此处只做尽力导出
            return null;
        }
    }

    /**
     * 按能力声明的参数 schema 校验并规范化外部传入参数（补默认值、类型转换与约束检查）。
     *
     * <p>schema 之外的键默认拒绝；仅 {@link #SCHEDULER_KEYS} 作为通用调度参数放行，
     * 并在此处做强类型与范围校验（N19）。
     *
     * @throws IllegalArgumentException 参数缺失、类型错误、未知键或违反约束时抛出
     */
    public static Map<String, Object> validateAndNormalize(List<ParamSchema> schemas, Map<String, Object> rawArgs) {
        Map<String, Object> input = rawArgs == null ? Map.of() : rawArgs;
        Map<String, Object> normalized = new LinkedHashMap<>();

        Set<String> declared = schemas.stream().map(ParamSchema::name).collect(Collectors.toSet());
        for (String key : input.keySet()) {
            if (declared.contains(key) || SCHEDULER_KEYS.contains(key)) {
                continue;
            }
            throw new IllegalArgumentException("未知参数: " + key);
        }
        normalizeSchedulerArgs(input, normalized, declared);

        for (ParamSchema schema : schemas) {
            Object raw = input.get(schema.name());
            if (raw == null || (raw instanceof String s && s.isEmpty() && schema.type() != ParamType.STRING)) {
                if (schema.required()) {
                    throw new IllegalArgumentException("缺少必填参数: " + schema.name());
                }
                if (schema.defaultValue() != null) {
                    normalized.put(schema.name(), schema.defaultValue());
                }
                continue;
            }
            Object converted = convertValue(schema, raw);
            checkConstraints(schema, converted);
            normalized.put(schema.name(), converted);
        }
        return normalized;
    }

    /**
     * 校验并规范化通用调度参数：{@code queue}/{@code preempt} 强类型布尔，
     * {@code start_time}/{@code end_time} 非负 tick，{@code timeout_ticks} 限制在
     * {@code 1..MAX_TIMEOUT_TICKS}（防 Long 溢出让任务永不结束）。
     */
    private static void normalizeSchedulerArgs(Map<String, Object> input, Map<String, Object> normalized,
                                               Set<String> declared) {
        for (String key : SCHEDULER_KEYS) {
            if (declared.contains(key) || !input.containsKey(key)) {
                continue;
            }
            Object raw = input.get(key);
            if (raw == null) {
                continue;
            }
            switch (key) {
                case "queue", "preempt" -> normalized.put(key, parseStrictBool(key, raw));
                case "start_time", "end_time" -> {
                    long value = parseLong(key, raw);
                    if (value < 0L) {
                        throw new IllegalArgumentException("参数 " + key + " 不能为负数，收到: " + raw);
                    }
                    normalized.put(key, value);
                }
                case "timeout_ticks" -> {
                    long value = parseLong(key, raw);
                    if (value <= 0L || value > MAX_TIMEOUT_TICKS) {
                        throw new IllegalArgumentException(
                                "参数 timeout_ticks 需在 1.." + MAX_TIMEOUT_TICKS + " 之间，收到: " + raw);
                    }
                    normalized.put(key, value);
                }
                default -> throw new IllegalArgumentException("未知参数: " + key);
            }
        }
    }

    private static boolean parseStrictBool(String name, Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            String text = s.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(text)) {
                return true;
            }
            if ("false".equals(text)) {
                return false;
            }
        }
        throw new IllegalArgumentException("参数 " + name + " 需要布尔值(true/false)，收到: " + raw);
    }

    private static long parseLong(String name, Object raw) {
        if (raw instanceof Number n) {
            checkFinite(name, n);
            return n.longValue();
        }
        try {
            return Long.parseLong(raw.toString().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("参数 " + name + " 需要整数，收到: " + raw);
        }
    }

    private static void checkFinite(String name, Number n) {
        if (n instanceof Double d && !Double.isFinite(d)) {
            throw new IllegalArgumentException("参数 " + name + " 需要有限数值，收到: " + d);
        }
        if (n instanceof Float f && !Float.isFinite(f)) {
            throw new IllegalArgumentException("参数 " + name + " 需要有限数值，收到: " + f);
        }
    }

    private static Object convertValue(ParamSchema schema, Object raw) {
        return switch (schema.type()) {
            case INT -> {
                long value;
                if (raw instanceof Number n) {
                    checkFinite(schema.name(), n);
                    value = n.longValue();
                } else {
                    try {
                        value = Long.parseLong(raw.toString().trim());
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("参数 " + schema.name() + " 需要整数，收到: " + raw);
                    }
                }
                if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 超出 32 位整数范围，收到: " + raw);
                }
                yield (int) value;
            }
            case FLOAT -> {
                double value;
                if (raw instanceof Number n) {
                    checkFinite(schema.name(), n);
                    value = n.doubleValue();
                } else {
                    try {
                        value = Double.parseDouble(raw.toString().trim());
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("参数 " + schema.name() + " 需要数值，收到: " + raw);
                    }
                }
                if (!Double.isFinite(value)) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 需要有限数值，收到: " + raw);
                }
                yield value;
            }
            case BOOL -> {
                if (raw instanceof Boolean b) {
                    yield b;
                }
                String s = raw.toString().trim().toLowerCase(Locale.ROOT);
                if ("true".equals(s) || "1".equals(s)) {
                    yield true;
                }
                if ("false".equals(s) || "0".equals(s)) {
                    yield false;
                }
                throw new IllegalArgumentException("参数 " + schema.name() + " 需要布尔值(true/false)，收到: " + raw);
            }
            case STRING -> raw.toString();
            case ENUM -> raw.toString().trim().toLowerCase(Locale.ROOT);
            case VEC3 -> {
                if (raw instanceof double[] arr && arr.length == 3) {
                    for (double v : arr) {
                        if (!Double.isFinite(v)) {
                            throw new IllegalArgumentException("参数 " + schema.name() + " 需要有限坐标，收到: " + raw);
                        }
                    }
                    yield arr;
                }
                String[] parts = raw.toString().trim().split(",");
                if (parts.length != 3) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 需要 x,y,z 坐标，收到: " + raw);
                }
                double[] vec = new double[3];
                try {
                    for (int i = 0; i < 3; i++) {
                        vec[i] = Double.parseDouble(parts[i].trim());
                    }
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 坐标格式错误: " + raw);
                }
                for (double v : vec) {
                    if (!Double.isFinite(v)) {
                        throw new IllegalArgumentException("参数 " + schema.name() + " 需要有限坐标，收到: " + raw);
                    }
                }
                yield vec;
            }
        };
    }

    private static void checkConstraints(ParamSchema schema, Object value) {
        String c = schema.constraints();
        switch (schema.type()) {
            case STRING -> {
                String text = value.toString();
                int codePoints = text.codePointCount(0, text.length());
                int[] len = parseLen(c);
                int min = len != null ? len[0] : 0;
                int max = len != null ? len[1] : DEFAULT_STRING_MAX_LEN;
                if (codePoints < min) {
                    throw new IllegalArgumentException(
                            "参数 " + schema.name() + " 长度不能小于 " + min + " 个字符，收到 " + codePoints + " 个");
                }
                if (codePoints > max) {
                    throw new IllegalArgumentException(
                            "参数 " + schema.name() + " 长度不能超过 " + max + " 个字符，收到 " + codePoints + " 个");
                }
            }
            case ENUM -> {
                if (c != null && c.contains("|")) {
                    Set<String> allowed = Arrays.stream(c.split("\\|"))
                            .map(s -> s.trim().toLowerCase(Locale.ROOT))
                            .collect(Collectors.toSet());
                    if (!allowed.contains(value.toString())) {
                        throw new IllegalArgumentException("参数 " + schema.name() + " 仅允许 [" + c + "]，收到: " + value);
                    }
                }
            }
            case INT, FLOAT -> {
                if (c != null && c.contains("..")) {
                    String[] bounds = c.split("\\.\\.", 2);
                    double v = ((Number) value).doubleValue();
                    if (!Double.isFinite(v)) {
                        throw new IllegalArgumentException("参数 " + schema.name() + " 需要有限数值，收到: " + value);
                    }
                    if (!bounds[0].isBlank()) {
                        double min = parseConstraintDouble(bounds[0].trim());
                        if (v < min) {
                            throw new IllegalArgumentException(
                                    "参数 " + schema.name() + " 不能小于 " + bounds[0].trim() + "，收到: " + value);
                        }
                    }
                    if (!bounds[1].isBlank()) {
                        double max = parseConstraintDouble(bounds[1].trim());
                        if (v > max) {
                            throw new IllegalArgumentException(
                                    "参数 " + schema.name() + " 不能大于 " + bounds[1].trim() + "，收到: " + value);
                        }
                    }
                }
            }
            default -> {
                // BOOL / VEC3 无额外约束
            }
        }
    }

    private static double parseConstraintDouble(String raw) {
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            // 非机读约束（描述性文字），忽略该边界
            return Double.NaN;
        }
    }

    /**
     * 解析 {@code len:min..max} / {@code len:max} 约束（按 code point 计）。
     *
     * @return {@code [min, max]}，未声明或无法解析时返回 {@code null}
     */
    private static int[] parseLen(String constraints) {
        if (constraints == null) {
            return null;
        }
        String c = constraints.trim();
        if (!c.startsWith("len:")) {
            return null;
        }
        String body = c.substring("len:".length()).trim();
        int sep = body.indexOf("..");
        try {
            if (sep < 0) {
                int exact = Integer.parseInt(body);
                return new int[]{exact, exact};
            }
            int min = Integer.parseInt(body.substring(0, sep).trim());
            int max = Integer.parseInt(body.substring(sep + 2).trim());
            return new int[]{min, max};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
