package io.hulotask.plugin;

/** Result of a task: exit code 0 is a success, any other value a failure. {@code output} is kept with the run. */
public record PluginResult(int exitCode, String output) {
    public static PluginResult success(String output) { return new PluginResult(0, output); }
    public static PluginResult failure(int exitCode, String output) { return new PluginResult(exitCode == 0 ? 1 : exitCode, output); }
}
