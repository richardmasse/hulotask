package io.hulotask.server.plugins;

import io.hulotask.plugin.HulotaskPlugin;
import java.io.IOException;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.jar.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A loaded plugin jar and its class loader. A private copy is loaded, so the installed file can be replaced or
 * deleted at any time (Windows locks open jars). The loader is closed once the last running task has finished.
 */
final class PluginJar {
    private static final Logger log = LoggerFactory.getLogger(PluginJar.class);
    private static final String API = "io.hulotask.plugin.";

    /** Shows plugins the JDK and the plugin API only: neither the server's classes nor its libraries. */
    private static final class ApiOnly extends ClassLoader {
        ApiOnly() { super(ClassLoader.getPlatformClassLoader()); }
        @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.startsWith(API) && name.indexOf('.', API.length()) < 0) return HulotaskPlugin.class.getClassLoader().loadClass(name);
            throw new ClassNotFoundException(name);
        }
    }

    final List<HulotaskPlugin> plugins = new ArrayList<>();
    private final Path copy;
    private String version;
    private URLClassLoader loader;
    private int running;
    private boolean retired, closed;

    PluginJar(Path file) throws Exception {
        copy = Files.createTempFile("hulotask-plugin-", ".jar");
        try {
            Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
            try (JarFile jar = new JarFile(copy.toFile())) {
                Manifest manifest = jar.getManifest();
                version = manifest == null ? null : manifest.getMainAttributes().getValue(Attributes.Name.IMPLEMENTATION_VERSION);
            }
            loader = new URLClassLoader(new URL[] {copy.toUri().toURL()}, new ApiOnly());
            inLoader(() -> { ServiceLoader.load(HulotaskPlugin.class, loader).forEach(plugins::add); return null; });
            if (plugins.isEmpty())
                throw new IllegalArgumentException("No plugin declared in META-INF/services/" + HulotaskPlugin.class.getName());
        } catch (Exception e) {
            if (loader != null) loader.close();
            Files.deleteIfExists(copy);
            throw e;
        }
    }

    String version() { return version; }

    /** Runs plugin code with its class loader as context, and turns linkage and similar errors into exceptions. */
    <T> T inLoader(Callable<T> code) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            return code.call();
        } catch (LinkageError | ServiceConfigurationError | StackOverflowError | AssertionError e) {
            throw new IllegalStateException(e.toString(), e);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    synchronized boolean acquire() {
        if (retired) return false;
        running++;
        return true;
    }

    void release() {
        synchronized (this) { running--; }
        closeIfIdle();
    }

    void retire() {
        synchronized (this) { retired = true; }
        closeIfIdle();
    }

    private void closeIfIdle() {
        synchronized (this) {
            if (!retired || running > 0 || closed) return;
            closed = true;
        }
        for (HulotaskPlugin plugin : plugins) {
            try { inLoader(() -> { plugin.close(); return null; }); } catch (Exception e) { log.warn("A plugin did not close properly", e); }
        }
        try { loader.close(); Files.deleteIfExists(copy); } catch (IOException e) { log.debug("Could not delete {}", copy, e); }
    }
}
