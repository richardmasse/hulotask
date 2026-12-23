package io.hulotask.plugins.filetransfer;

import io.hulotask.plugin.*;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Copies files between folders of the orchestrator's machine and SFTP servers, in any direction. The source file
 * can be deleted or moved to a dated backup folder, only once its copy is complete.
 *
 * <p>Optional settings in {@code transfert-de-fichiers.properties}: {@code known_hosts} (path of an OpenSSH
 * known_hosts file) and {@code accept-unknown-hosts} (true to skip the verification of unknown servers).</p>
 */
public class FileTransferPlugin implements HulotaskPlugin {
    private static final DateTimeFormatter DATED = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private volatile SftpEndpoint.Trust trust = new SftpEndpoint.Trust(null, false);

    @Override public String label() { return "Transfert de fichiers"; }
    @Override public String description() { return "Copie des fichiers entre un dossier et un serveur SFTP, dans les deux sens."; }

    @Override public void configure(Map<String, String> settings) {
        for (String key : settings.keySet())
            if (!Set.of("known_hosts", "accept-unknown-hosts").contains(key)) throw new IllegalArgumentException("Unknown setting: " + key);
        String known = settings.getOrDefault("known_hosts", "").trim();
        if (!known.isEmpty() && !new File(known).isFile()) throw new IllegalArgumentException("known_hosts file not found: " + known);
        trust = new SftpEndpoint.Trust(known.isEmpty() ? null : known,
                Boolean.parseBoolean(settings.getOrDefault("accept-unknown-hosts", "false").trim()));
    }

    // ------------------------------------------------------------------ form

    @Override public Map<String, Object> schema() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("type", choice("Type de source", "file", "Dossier (file)", "sftp", "Serveur SFTP"));
        source.put("path", field("string", "Chemin", "Dossier où chercher les fichiers"));
        source.put("pattern", with(field("string", "Fichiers à rechercher", "Par exemple *.txt ; plusieurs modèles séparés par un point-virgule"), "default", "*"));
        source.put("recursive", field("boolean", "Chercher dans les sous-répertoires", "L'arborescence est reproduite dans la destination."));
        source.put("delete", when(field("boolean", "Supprimer le fichier source", "Une fois le fichier copié"), "backup", false));
        source.put("backup", when(field("boolean", "Déplacer le fichier source en backup", "Une fois le fichier copié, dans backup / année / mois / jour"),
                "type", "file", "delete", false));
        source.put("backupPath", when(field("string", "Dossier de backup", "Vide : le dossier « backup » du chemin source"), "backup", true));
        source.putAll(server());
        Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("type", choice("Type de destination", "file", "Dossier (file)", "sftp", "Serveur SFTP"));
        destination.put("path", field("string", "Chemin", "Dossier de destination, créé s'il n'existe pas"));
        destination.putAll(server());
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("source", endpoint("Source", source));
        properties.put("destination", endpoint("Destination", destination));
        return Map.of("type", "object", "required", List.of("source", "destination"), "properties", properties);
    }

    private static Map<String, Object> server() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("host", when(field("string", "Hôte", null), "type", "sftp"));
        fields.put("port", when(with(field("integer", "Port", null), "default", 22), "type", "sftp"));
        fields.put("auth", when(choice("Type d'authentification", "login", "Login", "certificate", "Certificat"), "type", "sftp"));
        fields.put("username", when(field("string", "Login", null), "type", "sftp"));
        fields.put("password", when(with(field("string", "Mot de passe", "Chiffré à l'enregistrement. Avec un certificat : son mot de passe, s'il en a un."),
                "x-widget", "password"), "type", "sftp"));
        fields.put("certificate", when(field("string", "Chemin du certificat", "Clé privée (OpenSSH, PEM ou PPK) sur la machine de l'orchestrator"),
                "type", "sftp", "auth", "certificate"));
        fields.put("fingerprint", when(field("string", "Empreinte du serveur", "SHA256:… Si elle manque et que le serveur est inconnu, la tâche échoue et l'affiche."),
                "type", "sftp"));
        return fields;
    }

    /** {@code required} applies to the fields on display. */
    private static Map<String, Object> endpoint(String title, Map<String, Object> properties) {
        return Map.of("type", "object", "title", title, "properties", properties,
                "required", List.of("type", "path", "host", "auth", "username", "certificate"));
    }

    private static Map<String, Object> field(String type, String title, String description) {
        Map<String, Object> field = new LinkedHashMap<>(Map.of("type", type, "title", title));
        if (description != null) field.put("description", description);
        return field;
    }
    private static Map<String, Object> with(Map<String, Object> field, String name, Object value) { field.put(name, value); return field; }
    private static Map<String, Object> choice(String title, String a, String labelA, String b, String labelB) {
        return with(with(field("string", title, null), "enum", List.of(a, b)), "x-labels", Map.of(a, labelA, b, labelB));
    }
    private static Map<String, Object> when(Map<String, Object> field, Object... condition) {
        Map<String, Object> conditions = new LinkedHashMap<>();
        for (int i = 0; i < condition.length; i += 2) conditions.put((String) condition[i], condition[i + 1]);
        return with(field, "x-visible-when", conditions);
    }

    // ------------------------------------------------------------------ checks

    /** The parameters of one side. Messages name the field, never its value. */
    private record Side(String name, Map<?, ?> values) {
        static Side of(Map<String, Object> params, String name) {
            if (!(params.get(name) instanceof Map<?, ?> values)) throw new IllegalArgumentException("Fill in the " + name);
            return new Side(name, values);
        }
        String text(String field) {
            Object value = values.get(field);
            return value == null || value.toString().isBlank() ? null : value.toString().trim();
        }
        String required(String field) {
            String value = text(field);
            if (value == null) throw new IllegalArgumentException("Missing field in the " + name + ": " + field);
            return value;
        }
        boolean flag(String field) { return Boolean.parseBoolean(text(field)); }
        boolean dynamic(String field) { String value = text(field); return value != null && value.contains("${"); }
        boolean sftp() { return is("type", "file", "sftp"); }
        boolean certificate() { return is("auth", "login", "certificate"); }
        private boolean is(String field, String no, String yes) {
            String value = required(field);
            if (!value.equals(no) && !value.equals(yes)) throw new IllegalArgumentException("Invalid " + field + " in the " + name + ": " + no + " or " + yes);
            return value.equals(yes);
        }
        int port() {
            String value = text("port");
            if (value == null) return 22;
            if (!value.matches("\\d{1,5}") || Integer.parseInt(value) < 1 || Integer.parseInt(value) > 65535)
                throw new IllegalArgumentException("Invalid port in the " + name);
            return Integer.parseInt(value);
        }
        void check() {
            required("path");
            if (dynamic("type") || !sftp()) return;
            required("host");
            required("username");
            if (!dynamic("port")) port();
            if (dynamic("auth")) return;
            required(certificate() ? "certificate" : "password");
        }
    }

    @Override public void validate(Map<String, Object> params) {
        Side source = Side.of(params, "source"), destination = Side.of(params, "destination");
        source.check();
        destination.check();
        if (!source.dynamic("pattern") && source.text("pattern") != null) NamePattern.of(source.text("pattern"));
        if (source.flag("delete") && source.flag("backup")) throw new IllegalArgumentException("Choose either delete or backup for the source files");
        if (source.flag("backup") && !source.dynamic("type") && source.sftp()) throw new IllegalArgumentException("backup only applies to a folder source");
    }

    // ------------------------------------------------------------------ transfer

    @Override public PluginResult execute(PluginContext context) throws Exception {
        validate(context.params());
        try {
            return transfer(context, Side.of(context.params(), "source"), Side.of(context.params(), "destination"));
        } catch (Exception e) {
            if (!(e instanceof InterruptedException) && SftpEndpoint.interrupted(e)) {
                Thread.interrupted();
                throw (InterruptedException) new InterruptedException("Transfer stopped").initCause(e);
            }
            throw e;
        }
    }

    private Endpoint open(Side side, boolean create, PluginContext context) throws Exception {
        if (!side.sftp()) return new LocalEndpoint(side.required("path"), create);
        Object password = side.values().get("password"); // not trimmed: spaces are significant
        SftpEndpoint.Login login = new SftpEndpoint.Login(side.required("host"), side.port(), side.required("username"),
                password == null || password.toString().isEmpty() ? null : password.toString(),
                side.certificate() ? side.required("certificate") : null, side.text("fingerprint"));
        context.log("Connecting to " + login);
        return new SftpEndpoint(login, trust, side.required("path"), create, context::log);
    }

    private PluginResult transfer(PluginContext context, Side from, Side to) throws Exception {
        NamePattern pattern = NamePattern.of(from.text("pattern") == null ? "*" : from.text("pattern"));
        boolean delete = from.flag("delete"), backup = from.flag("backup");
        try (Endpoint source = open(from, false, context); Endpoint destination = open(to, true, context)) {
            Path backups = backup ? backupFolder(source, from.text("backupPath")) : null;
            List<String> files = source.list(pattern, from.flag("recursive"));
            if (sameMachine(source, destination)) files = outside(files, source, destination);
            context.log(files.size() + " file(s) found");
            long total = 0;
            for (int i = 0; i < files.size(); i++) {
                String file = files.get(i);
                long bytes;
                try (Counter content = new Counter(source.read(file))) {
                    destination.write(file, content, content::bytes);
                    bytes = content.bytes();
                }
                long size = source.size(file);
                if (size != bytes)
                    throw new IOException(file + " changed during the transfer (" + bytes + " bytes copied, " + size + " now); the source file was kept");
                String after = "";
                if (delete) { source.delete(file); after = ", source deleted"; }
                else if (backup) after = ", moved to " + ((LocalEndpoint) source).backup(file, backups);
                total += bytes;
                context.log(file + ": " + bytes + " bytes copied" + after);
                context.progress((i + 1) * 100 / files.size());
            }
            return PluginResult.success(files.size() + " file(s) transferred, " + total + " bytes");
        }
    }

    /** Today's backup folder. The whole backup tree is left out of the search. */
    private static Path backupFolder(Endpoint source, String path) throws IOException {
        Path folder = path == null ? Path.of(source.location(), "backup") : Path.of(path);
        folder = Files.createDirectories(folder.toAbsolutePath().normalize()).toRealPath();
        if (Path.of(source.location()).startsWith(folder)) throw new IllegalArgumentException("The backup folder cannot contain the source folder");
        source.skip(folder.toString());
        return folder.resolve(LocalDate.now().format(DATED));
    }

    private static boolean sameMachine(Endpoint a, Endpoint b) {
        return a instanceof SftpEndpoint x ? b instanceof SftpEndpoint y && x.server().equals(y.server()) : b instanceof LocalEndpoint;
    }

    /** Leaves out files already in the destination, when it is inside the source folder. */
    private static List<String> outside(List<String> files, Endpoint source, Endpoint destination) {
        String from = folder(source), to = folder(destination);
        if (from.equals(to)) throw new IllegalArgumentException("The source and the destination are the same folder");
        return files.stream().filter(file -> !(from + file).startsWith(to)).toList();
    }
    private static String folder(Endpoint endpoint) {
        String path = endpoint instanceof LocalEndpoint ? endpoint.location().replace(File.separatorChar, '/') : endpoint.location();
        return path.endsWith("/") ? path : path + "/";
    }

    /** Counts what is read, and stops a transfer when the task is cancelled. */
    private static final class Counter extends FilterInputStream {
        private long bytes;
        Counter(InputStream in) { super(in); }
        long bytes() { return bytes; }
        private void check() throws InterruptedIOException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Transfer stopped");
        }
        @Override public int read() throws IOException { check(); int value = in.read(); if (value >= 0) bytes++; return value; }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            check();
            int count = in.read(buffer, offset, length);
            if (count > 0) bytes += count;
            return count;
        }
    }
}
