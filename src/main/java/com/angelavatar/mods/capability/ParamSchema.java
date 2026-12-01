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
        if (constraints != null && !constraints.isBlank()) {
            if (type == ParamType.ENUM && constraints.contains("|")) {
                List<String> enumValues = Arrays.stream(constraints.split("\\|"))
                        .map(s -> s.trim().toLowerCase(Locale.ROOT))
                        .toList();
                prop.put("enum", enumValues);
            } else if ((type == ParamType.INT || type == ParamType.FLOAT) && constraints.contains("..")) {
                String[] bounds = constraints.split("\\.\\.", 2);
                if (!bounds[0].isBlank()) {
                    prop.put("minimum", parseBound(bounds[0].trim()));
                }
                if (!bounds[1].isBlank()) {
                    prop.put("maximum", parseBound(bounds[1].trim()));
                }
            }
        }
        if (!required && defaultValue != null && !(defaultValue instanceof String s && s.isEmpty())) {
            prop.put("default", defaultValue);
        }
        return prop;
    }

    private Number parseBound(String raw) {
        return type == ParamType.INT ? Integer.parseInt(raw) : Double.parseDouble(raw);
    }

    /**
     * 按能力声明的参数 schema 校验并规范化外部传入参数（补默认值、类型转换与约束检查）。
     *
     * @throws IllegalArgumentException 参数缺失、类型错误或违反约束时抛出
     */
    public static Map<String, Object> validateAndNormalize(List<ParamSchema> schemas, Map<String, Object> rawArgs) {
        Map<String, Object> input = rawArgs == null ? Map.of() : rawArgs;
        Map<String, Object> normalized = new LinkedHashMap<>(input);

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

    private static Object convertValue(ParamSchema schema, Object raw) {
        return switch (schema.type()) {
            case INT -> {
                if (raw instanceof Number n) {
                    yield n.intValue();
                }
                try {
                    yield Integer.parseInt(raw.toString().trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 需要整数，收到: " + raw);
                }
            }
            case FLOAT -> {
                if (raw instanceof Number n) {
                    yield n.doubleValue();
                }
                try {
                    yield Double.parseDouble(raw.toString().trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 需要数值，收到: " + raw);
                }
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
                    yield arr;
                }
                String[] parts = raw.toString().trim().split(",");
                if (parts.length != 3) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 需要 x,y,z 坐标，收到: " + raw);
                }
                try {
                    yield new double[]{
                            Double.parseDouble(parts[0].trim()),
                            Double.parseDouble(parts[1].trim()),
                            Double.parseDouble(parts[2].trim())
                    };
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 坐标格式错误: " + raw);
                }
            }
        };
    }

    private static void checkConstraints(ParamSchema schema, Object value) {
        String c = schema.constraints();
        if (c == null || c.isBlank()) {
            return;
        }
        if (schema.type() == ParamType.ENUM && c.contains("|")) {
            Set<String> allowed = Arrays.stream(c.split("\\|"))
                    .map(s -> s.trim().toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            if (!allowed.contains(value.toString())) {
                throw new IllegalArgumentException("参数 " + schema.name() + " 仅允许 [" + c + "]，收到: " + value);
            }
        } else if ((schema.type() == ParamType.INT || schema.type() == ParamType.FLOAT) && c.contains("..")) {
            String[] bounds = c.split("\\.\\.", 2);
            double v = ((Number) value).doubleValue();
            if (!bounds[0].isBlank()) {
                double min = Double.parseDouble(bounds[0].trim());
                if (v < min) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 不能小于 " + bounds[0] + "，收到: " + value);
                }
            }
            if (!bounds[1].isBlank()) {
                double max = Double.parseDouble(bounds[1].trim());
                if (v > max) {
                    throw new IllegalArgumentException("参数 " + schema.name() + " 不能大于 " + bounds[1] + "，收到: " + value);
                }
            }
        }
    }
}
