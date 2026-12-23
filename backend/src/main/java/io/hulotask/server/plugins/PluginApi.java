package io.hulotask.server.plugins;

import io.hulotask.server.engine.EventBus;
import io.hulotask.server.security.Access;
import java.io.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Plugin administration, for super administrators: a plugin runs inside the server process. */
@RestController
@RequestMapping("/api/installed-plugins")
public class PluginApi {
    private final PluginManager plugins;
    private final Access access;
    private final EventBus events;

    public PluginApi(PluginManager plugins, Access access, EventBus events) {
        this.plugins = plugins; this.access = access; this.events = events;
    }

    public record Overview(String directory, boolean uploadEnabled, List<PluginManager.Installed> plugins) {}

    @GetMapping
    public Overview list() {
        access.requireAdmin();
        return new Overview(plugins.directory().toString(), plugins.uploadEnabled(), plugins.installed());
    }

    /** Takes into account jars and settings copied into the directory. */
    @PostMapping("/reload")
    public Overview reload() {
        access.requireAdmin();
        plugins.reload();
        return changed();
    }

    @PostMapping
    public Overview install(@RequestParam("file") MultipartFile file) throws IOException {
        access.requireAdmin();
        try (InputStream content = file.getInputStream()) { plugins.install(file.getOriginalFilename(), content); }
        return changed();
    }

    @DeleteMapping("/{file}")
    public Overview uninstall(@PathVariable String file) {
        access.requireAdmin();
        plugins.uninstall(file);
        return changed();
    }

    private Overview changed() {
        events.publish(EventBus.Event.global("catalog", "plugins"));
        return list();
    }
}
