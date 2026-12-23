package io.hulotask.protocol;

import java.text.Normalizer;
import java.util.Locale;

/** Derives identifiers from display names: "Clôture du mois" becomes "cloture-du-mois". Same rule as slug() in the console. */
public final class Slugs {
    public static final int MAX_LENGTH = 70;

    private Slugs() {}

    /** Lowercase letters, digits and single hyphens; empty when the name has no Latin letter or digit. */
    public static String of(String name) {
        if (name == null) return "";
        String plain = Normalizer.normalize(name.replace("œ", "oe").replace("Œ", "oe").replace("æ", "ae").replace("Æ", "ae").replace("ß", "ss"),
                Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
        String slug = trim(plain.replaceAll("[^a-z0-9]+", "-"));
        return slug.length() > MAX_LENGTH ? trim(slug.substring(0, MAX_LENGTH)) : slug;
    }

    private static String trim(String value) { return value.replaceAll("^-+|-+$", ""); }
}
