package io.hulotask.job;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.protocol.AgentProtocol.JobDescriptor;
import io.hulotask.protocol.Slugs;
import java.lang.reflect.*;
import java.util.*;

/** A {@link HulotaskJob} method bound to its bean, with its parameter bindings and published descriptor. */
public final class RegisteredJob {
    private static final String NAMESPACE = "[a-z0-9][a-z0-9_-]{0,39}";
    private static final String ID = "[a-zA-Z0-9_.-]{1,120}";

    private record Binding(String name, JavaType type, boolean context, boolean optional, boolean required, String defaultValue) {}

    private final Object bean;
    private final Method method;
    private final List<Binding> bindings = new ArrayList<>();
    private final JobDescriptor descriptor;
    private final ObjectMapper mapper;

    RegisteredJob(Object bean, Method method, HulotaskJob annotation, ObjectMapper mapper) {
        this.bean = bean;
        this.method = method;
        this.mapper = mapper;
        method.setAccessible(true);
        String id = !annotation.id().isBlank() ? annotation.id() : annotation.name().isBlank() ? method.getName()
                : annotation.name().matches(ID) ? annotation.name() : Slugs.of(annotation.name());
        if (!id.matches(ID))
            throw new IllegalStateException("@HulotaskJob on " + method + ": '" + id + "' is not a valid identifier; set id (letters, digits, dots, underscores, hyphens)");
        String namespace = annotation.namespace().isBlank() ? "default" : annotation.namespace();
        if (!namespace.matches(NAMESPACE))
            throw new IllegalStateException("@HulotaskJob on " + method + ": invalid namespace '" + namespace + "' (1-40 lowercase letters, digits, hyphens or underscores)");
        String name = "default".equals(namespace) ? id : namespace + "." + id;
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (Parameter parameter : method.getParameters()) {
            if (parameter.getType() == JobContext.class) {
                bindings.add(new Binding(null, null, true, false, false, null));
                continue;
            }
            HulotaskParam param = parameter.getAnnotation(HulotaskParam.class);
            String paramName = param != null && !param.value().isBlank() ? param.value() : parameter.getName();
            if (!parameter.isNamePresent() && (param == null || param.value().isBlank()))
                throw new IllegalStateException("Job " + name + ": annotate parameter " + parameter.getName()
                        + " with @HulotaskParam(\"name\") or compile with -parameters");
            boolean optional = parameter.getType() == Optional.class;
            String defaultValue = param == null || param.defaultValue().isEmpty() ? null : param.defaultValue();
            boolean isRequired = !optional && defaultValue == null && (param == null || param.required());
            Type valueType = optional ? ParamSchemas.argument(parameter.getParameterizedType(), 0) : parameter.getParameterizedType();
            Map<String, Object> schema = new LinkedHashMap<>(ParamSchemas.of(valueType));
            schema.put("title", paramName);
            if (param != null && !param.description().isBlank()) schema.put("description", param.description());
            if (defaultValue != null) schema.put("default", defaultValue);
            properties.put(paramName, schema);
            if (isRequired) required.add(paramName);
            bindings.add(new Binding(paramName, mapper.getTypeFactory().constructType(valueType), false, optional, isRequired, defaultValue));
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) schema.put("required", required);
        descriptor = new JobDescriptor(name, annotation.description().isBlank() ? null : annotation.description(), schema,
                annotation.timeoutSeconds(), annotation.retries(), annotation.retryDelaySeconds(),
                annotation.concurrency() > 0 ? annotation.concurrency() : null,
                namespace, annotation.name().isBlank() || annotation.name().equals(id) ? null : annotation.name());
    }

    /** Key of the job: its id in the default namespace, {@code namespace.id} elsewhere. */
    public String name() { return descriptor.name(); }
    public JobDescriptor descriptor() { return descriptor; }
    public Method method() { return method; }

    /** Binds parameters and invokes the method. Exceptions thrown by the job are unwrapped. */
    public Object invoke(Map<String, Object> params, JobContext context) throws Exception {
        Object[] arguments = new Object[bindings.size()];
        for (int i = 0; i < arguments.length; i++) {
            Binding binding = bindings.get(i);
            if (binding.context()) { arguments[i] = context; continue; }
            Object raw = params == null ? null : params.get(binding.name());
            if ((raw == null || "".equals(raw)) && binding.defaultValue() != null) raw = binding.defaultValue();
            if (raw == null && binding.required()) throw new IllegalArgumentException("Missing parameter '" + binding.name() + "'");
            Object value;
            try {
                value = raw == null ? null : mapper.convertValue(raw, binding.type());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Parameter '" + binding.name() + "': cannot convert " + raw + " to " + binding.type().getRawClass().getSimpleName(), e);
            }
            if (value == null && binding.type().isPrimitive()) throw new IllegalArgumentException("Missing parameter '" + binding.name() + "'");
            arguments[i] = binding.optional() ? Optional.ofNullable(value) : value;
        }
        try {
            return method.invoke(bean, arguments);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception cause) throw cause;
            if (e.getCause() instanceof Error error) throw error;
            throw e;
        }
    }
}
