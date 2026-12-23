package io.hulotask.plugins.filetransfer;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** A folder of the machine (or container) that runs the orchestrator. */
final class LocalEndpoint implements Endpoint {
    private final Path root;
    private Path skipped;

    LocalEndpoint(String path, boolean create) throws IOException {
        Path folder = Path.of(path).toAbsolutePath().normalize();
        if (create) Files.createDirectories(folder);
        if (!Files.isDirectory(folder)) throw new NoSuchFileException("Folder not found on the orchestrator's machine: " + folder);
        root = folder.toRealPath();
    }

    @Override public String location() { return root.toString(); }
    @Override public void skip(String location) { skipped = Path.of(location); }

    @Override public List<String> list(NamePattern pattern, boolean recursive) throws IOException {
        List<String> files = new ArrayList<>();
        Files.walkFileTree(root, Set.of(), recursive ? Integer.MAX_VALUE : 1, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
                return folder.equals(skipped) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (Files.isRegularFile(file) && pattern.matches(file.getFileName().toString()))
                    files.add(root.relativize(file).toString().replace(File.separatorChar, '/'));
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(files);
        return files;
    }

    /** Names may come from a remote server: they must stay inside the folder. */
    private static Path inside(Path folder, String file) {
        Path path = folder.resolve(file).normalize();
        if (!path.startsWith(folder) || path.equals(folder)) throw new IllegalArgumentException("Refused file name: " + file);
        return path;
    }

    @Override public long size(String file) throws IOException { return Files.size(inside(root, file)); }
    @Override public InputStream read(String file) throws IOException { return Files.newInputStream(inside(root, file)); }
    @Override public void delete(String file) throws IOException { Files.delete(inside(root, file)); }

    @Override public void write(String file, InputStream content, Count count) throws IOException {
        Path target = inside(root, file), temporary = target.resolveSibling(target.getFileName() + TEMPORARY);
        Files.createDirectories(target.getParent());
        try {
            Files.copy(content, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Moves a file under {@code folder}, and never replaces an earlier backup. */
    Path backup(String file, Path folder) throws IOException {
        Path target = inside(folder, file), free = target;
        Files.createDirectories(target.getParent());
        for (int i = 1; Files.exists(free, LinkOption.NOFOLLOW_LINKS); i++) free = target.resolveSibling(target.getFileName() + "." + i);
        return Files.move(inside(root, file), free);
    }

    @Override public void close() {}
}
