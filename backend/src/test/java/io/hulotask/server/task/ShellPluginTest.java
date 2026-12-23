package io.hulotask.server.task;

import static org.junit.jupiter.api.Assertions.*;

import io.hulotask.server.workflow.Definitions;
import io.hulotask.server.workflow.Flow;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ShellPluginTest {
    @Test void windowsPathIsInheritedWhateverItsCase() {
        Map<String, String> env = ShellPlugin.allowedEnvironment(
                Map.of("Path", "C:\\Windows\\System32\\OpenSSH", "userprofile", "C:\\Users\\me"), true);
        assertEquals("C:\\Windows\\System32\\OpenSSH", env.get("PATH"));
        assertEquals("C:\\Users\\me", env.get("USERPROFILE"));
    }

    @Test void unixNamesAreCaseSensitiveAndHomeIsInherited() {
        Map<String, String> env = ShellPlugin.allowedEnvironment(Map.of("PATH", "/usr/bin:/bin", "Path", "/wrong", "HOME", "/home/orchestrator"), false);
        assertEquals(Map.of("PATH", "/usr/bin:/bin", "HOME", "/home/orchestrator"), env);
    }

    @Test void serverSecretsAreNotInherited() {
        Map<String, String> inherited = Map.of("PATH", "/usr/bin", "HULOTASK_ADMIN_PASSWORD", "x", "HULOTASK_AGENT_TOKENS", "y");
        assertEquals(Map.of("PATH", "/usr/bin"), ShellPlugin.allowedEnvironment(inherited, false));
        assertEquals(Map.of("PATH", "/usr/bin"), ShellPlugin.allowedEnvironment(inherited, true));
    }

    @Test void placeholdersAreReplacedInTheCommand() {
        Flow.Task task = new Flow.Task("t", null, "shell", null, null, "echo Workflow ${item} ${inputs.env} ${execution.id}",
                null, null, null, null, null, null, null, null, null, null, null, null, null, List.of("1", "2"), null);
        Flow.Task resolved = Definitions.interpolate(task, Map.of("env", "prod"), "2", "run-1");
        assertEquals("echo Workflow 2 prod run-1", resolved.command());
        assertEquals(List.of("1", "2"), resolved.forEach());
    }
}
