package io.hulotask.plugins.filetransfer;

import java.util.regex.Pattern;

/** File name patterns such as {@code *.txt;report-??.csv}: {@code *} and {@code ?} are the only wildcards. */
record NamePattern(Pattern regex) {
    static NamePattern of(String text) {
        StringBuilder regex = new StringBuilder();
        for (String part : text.split("[;,]")) {
            if (part.isBlank()) continue;
            if (part.contains("/") || part.contains("\\")) throw new IllegalArgumentException("The pattern applies to file names: put folders in the path");
            if (!regex.isEmpty()) regex.append('|');
            for (char c : part.trim().toCharArray()) regex.append(c == '*' ? ".*" : c == '?' ? "." : Pattern.quote(String.valueOf(c)));
        }
        if (regex.isEmpty()) throw new IllegalArgumentException("Enter a file pattern, for example *.txt");
        return new NamePattern(Pattern.compile(regex.toString(), Pattern.DOTALL));
    }

    boolean matches(String name) { return !name.endsWith(Endpoint.TEMPORARY) && regex.matcher(name).matches(); }
}
