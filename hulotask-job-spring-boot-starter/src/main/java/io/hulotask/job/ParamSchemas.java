package io.hulotask.job;

import java.lang.reflect.*;
import java.math.*;
import java.time.*;
import java.util.*;

/** Derives JSON Schemas from Java types, so the console can generate a form for each job. */
public final class ParamSchemas {
    private ParamSchemas() {}

    public static Map<String, Object> of(Type type) { return of(type, 0); }

    private static Map<String, Object> of(Type type, int depth) {
        Map<String, Object> schema = new LinkedHashMap<>();
        Class<?> raw = raw(type);
        if (raw == Optional.class) return of(argument(type, 0), depth);
        if (raw == String.class || raw == char.class || raw == Character.class || CharSequence.class.isAssignableFrom(raw)) schema.put("type", "string");
        else if (raw == boolean.class || raw == Boolean.class) schema.put("type", "boolean");
        else if (raw == int.class || raw == long.class || raw == short.class || raw == byte.class || raw == Integer.class || raw == Long.class
                || raw == Short.class || raw == Byte.class || raw == BigInteger.class) schema.put("type", "integer");
        else if (raw == double.class || raw == float.class || raw == Double.class || raw == Float.class || raw == BigDecimal.class
                || Number.class.isAssignableFrom(raw)) schema.put("type", "number");
        else if (raw.isEnum()) {
            schema.put("type", "string");
            schema.put("enum", Arrays.stream(raw.getEnumConstants()).map(c -> ((Enum<?>) c).name()).toList());
        } else if (raw == LocalDate.class) format(schema, "date");
        else if (raw == LocalDateTime.class || raw == Instant.class || raw == OffsetDateTime.class || raw == ZonedDateTime.class) format(schema, "date-time");
        else if (raw == LocalTime.class) format(schema, "time");
        else if (raw == YearMonth.class) { format(schema, "month"); schema.put("pattern", "^\\d{4}-\\d{2}$"); }
        else if (raw == Duration.class) format(schema, "duration");
        else if (raw == UUID.class) format(schema, "uuid");
        else if (raw.isArray()) { schema.put("type", "array"); schema.put("items", of(raw.getComponentType(), depth + 1)); }
        else if (Collection.class.isAssignableFrom(raw)) { schema.put("type", "array"); schema.put("items", of(argument(type, 0), depth + 1)); }
        else if (Map.class.isAssignableFrom(raw)) { schema.put("type", "object"); schema.put("additionalProperties", of(argument(type, 1), depth + 1)); }
        else if (depth < 4 && raw.isRecord()) {
            Map<String, Object> properties = new LinkedHashMap<>();
            List<String> required = new ArrayList<>();
            for (RecordComponent component : raw.getRecordComponents()) {
                properties.put(component.getName(), of(component.getGenericType(), depth + 1));
                if (component.getType().isPrimitive()) required.add(component.getName());
            }
            schema.put("type", "object");
            schema.put("properties", properties);
            if (!required.isEmpty()) schema.put("required", required);
        } else if (depth < 4 && raw != Object.class && !raw.isInterface() && !raw.getName().startsWith("java.")) {
            Map<String, Object> properties = new LinkedHashMap<>();
            for (Field field : raw.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers())) continue;
                properties.put(field.getName(), of(field.getGenericType(), depth + 1));
            }
            schema.put("type", "object");
            schema.put("properties", properties);
        } else schema.put("type", "string");
        return schema;
    }

    private static void format(Map<String, Object> schema, String format) {
        schema.put("type", "string");
        schema.put("format", format);
    }

    static Class<?> raw(Type type) {
        if (type instanceof Class<?> c) return c;
        if (type instanceof ParameterizedType p) return (Class<?>) p.getRawType();
        if (type instanceof GenericArrayType) return Object[].class;
        return Object.class;
    }

    static Type argument(Type type, int index) {
        if (type instanceof ParameterizedType p && p.getActualTypeArguments().length > index) return p.getActualTypeArguments()[index];
        return Object.class;
    }
}
