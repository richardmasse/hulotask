package io.hulotask.server.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Encrypts the password fields of plugin tasks ({@code "x-widget": "password"} in the plugin's schema) before a
 * definition is stored. A token is {@code enc:v1:<namespace>:<data>}, AES-256-GCM with a key derived from
 * {@code hulotask.secret-key}. The namespace and the task type are authenticated: a token copied from another
 * namespace is refused when a definition is saved.
 */
@Component
public class Secrets {
    private static final String PREFIX = "enc:v1:";
    private static final int IV = 12, TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public Secrets(@Value("${hulotask.secret-key}") String passphrase) {
        if (passphrase == null || passphrase.length() < 16) throw new IllegalArgumentException("HULOTASK_SECRET_KEY needs at least 16 characters");
        try {
            key = new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(passphrase.getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean isToken(String value) { return value != null && value.startsWith(PREFIX); }

    public static String namespaceOf(String token) {
        String rest = token.substring(PREFIX.length());
        int end = rest.indexOf(':');
        return end < 0 ? "" : rest.substring(0, end);
    }

    public String encrypt(String plain, String namespace, String type) {
        try {
            byte[] iv = new byte[IV];
            random.nextBytes(iv);
            byte[] data = cipher(Cipher.ENCRYPT_MODE, iv, namespace, type).doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + namespace + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(IV + data.length).put(iv).put(data).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public String decrypt(String token, String type) {
        try {
            String namespace = namespaceOf(token);
            byte[] data = Base64.getUrlDecoder().decode(token.substring(PREFIX.length() + namespace.length() + 1));
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(data, IV), namespace, type);
            return new String(cipher.doFinal(data, IV, data.length - IV), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalArgumentException("A stored password cannot be read (the server's secret key changed, or the value was edited): enter it again");
        }
    }

    private Cipher cipher(int mode, byte[] iv, String namespace, String type) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
        cipher.updateAAD((namespace + "|" + type).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    /** Paths of the password fields of a schema, nested objects included. */
    public static List<List<String>> fields(Map<String, Object> schema) {
        List<List<String>> result = new ArrayList<>();
        if (schema.get("properties") instanceof Map<?, ?> properties) properties.forEach((name, value) -> {
            if (!(value instanceof Map<?, ?> property)) return;
            if ("password".equals(property.get("x-widget"))) result.add(List.of(name.toString()));
            else {
                @SuppressWarnings("unchecked") Map<String, Object> nested = (Map<String, Object>) property;
                for (List<String> path : fields(nested)) {
                    List<String> full = new ArrayList<>(List.of(name.toString()));
                    full.addAll(path);
                    result.add(full);
                }
            }
        });
        return result;
    }

    /**
     * Parameters of a run with their stored passwords in clear. Only tokens written in the definition are
     * decrypted: one received through an input stays as it is.
     */
    public Map<String, Object> open(Map<String, Object> params, Map<String, Object> definition, Map<String, Object> schema, String type) {
        if (params == null || definition == null) return params == null ? Map.of() : params;
        Map<String, Object> result = params;
        for (List<String> path : fields(schema))
            if (at(definition, path) instanceof String token && isToken(token)) result = with(result, path, decrypt(token, type));
        return result;
    }

    private static Object at(Object value, List<String> path) {
        for (String name : path) value = value instanceof Map<?, ?> map ? map.get(name) : null;
        return value;
    }

    private static Map<String, Object> with(Map<String, Object> map, List<String> path, Object value) {
        Map<String, Object> copy = new LinkedHashMap<>(map);
        @SuppressWarnings("unchecked") Map<String, Object> child = path.size() == 1 ? null : (Map<String, Object>) copy.get(path.getFirst());
        copy.put(path.getFirst(), child == null ? value : with(child, path.subList(1, path.size()), value));
        return copy;
    }
}
