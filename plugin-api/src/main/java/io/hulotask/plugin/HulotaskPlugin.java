package io.hulotask.plugin;

import java.util.Map;

/**
 * A task type installed as a jar in the orchestrator's plugins directory.
 *
 * <p>Declare implementations in {@code META-INF/services/io.hulotask.plugin.HulotaskPlugin}. They
 * need a public no-argument constructor. Each jar has its own class loader, which sees only the JDK, this API
 * and the jar's content: bundle every other dependency. One instance serves concurrent tasks, so keep the
 * state of a run out of fields.</p>
 */
public interface HulotaskPlugin extends AutoCloseable {
    /** Name shown in the designer. */
    String label();

    /**
     * Value of {@code type:} in workflows, and name of the settings file. By default ({@code null}) it is derived
     * from {@link #label()}: "SQL Server Agent" gives {@code sql-server-agent}. Override it only to keep the type
     * of existing workflows when the label changes: 2–40 lowercase letters, digits and hyphens, starting with a letter.
     */
    default String type() { return null; }

    /** Shown in grey under the name. */
    default String description() { return ""; }

    /**
     * Called once, before any task, with the content of {@code <type>.properties} in the plugins directory
     * (empty when there is no such file). Keep shared credentials there. An exception disables the
     * plugin and is shown to administrators.
     */
    default void configure(Map<String, String> settings) throws Exception {}

    /** JSON Schema (type object) of the task's {@code params}: drives the designer's form, required and unknown parameters.
     * Extensions: {@code "x-widget": "password"} is stored encrypted and reaches {@link #execute} in clear;
     * {@code "x-visible-when": {field: value}} shows a field for some values of its siblings; {@code "x-labels"} names enum values. */
    default Map<String, Object> schema() { return Map.of("type", "object", "properties", Map.of()); }

    /**
     * Additional checks when a workflow is saved. Values may still contain expressions such as
     * <code>${inputs.name}</code>. Throw {@link IllegalArgumentException} with a message for the user.
     */
    default void validate(Map<String, Object> params) {}

    /**
     * Runs the task. Any exception fails it. The thread is interrupted when the task is cancelled or exceeds its
     * timeout: let {@link InterruptedException} propagate, after stopping the remote work if needed.
     */
    PluginResult execute(PluginContext context) throws Exception;

    /** Called when the plugin is removed or reloaded, once its running tasks are finished. */
    @Override default void close() throws Exception {}
}
