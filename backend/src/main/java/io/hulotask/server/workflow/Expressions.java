package io.hulotask.server.workflow;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.Temporal;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.jexl3.*;
import org.apache.commons.jexl3.introspection.JexlPermissions;

/**
 * Sandboxed expressions of the ƒx fields ({@code ${...}}) and of task conditions, evaluated with Apache JEXL.
 *
 * <p>An expression reads only {@code inputs}, {@code item} and {@code execution.id}, and calls only the
 * functions of {@link Functions}: no Java class, method, constructor or field is reachable, and loops,
 * assignments, lambdas and scripts are disabled. Expressions are thus bounded and free of side effects.</p>
 *
 * <p>Compatibility: {@code ${inputs.x}}, {@code ${item}} and {@code ${execution.id}} keep their exact former
 * behaviour, a {@code ${...}} that is not an expression (such as {@code ${HOME}} in a shell command) is kept
 * as written, and a condition {@code inputs.x == value} without quotes or operators still compares to the text
 * {@code value}.</p>
 */
public final class Expressions {
    /** An expression that cannot be read or evaluated. Its message is meant for the workflow's author. */
    public static final class ExpressionException extends IllegalArgumentException {
        public ExpressionException(String message) { super(message); }
    }

    private static final Pattern LEGACY = Pattern.compile("inputs\\.([a-zA-Z0-9_-]+)|item|execution\\.id");
    private static final Pattern LEGACY_CONDITION = Pattern.compile("inputs\\.([a-zA-Z0-9_-]+) == (.+)");
    private static final Pattern CONTEXT = Pattern.compile("(?<![\\w.$])(inputs|item|execution)\\b");
    private static final Pattern CALL = Pattern.compile("(?<![\\w.$])([A-Za-z_]\\w*)\\s*\\(");
    private static final Pattern METHOD_CALL = Pattern.compile("\\.\\s*([A-Za-z_]\\w*)\\s*\\(");
    private static final Pattern STRING = Pattern.compile("'(?:[^'\\\\]|\\\\.)*'|\"(?:[^\"\\\\]|\\\\.)*\"");
    private static final Set<String> TEMPLATE_VARIABLES = Set.of("inputs", "item", "execution");
    private static final Set<String> CONDITION_VARIABLES = Set.of("inputs", "execution");
    /** Functions built into JEXL that are harmless. */
    private static final Set<String> BUILTINS = Set.of("size", "empty");
    private static final int MAX_LENGTH = 2000;

    /** Names of the functions an expression may call, for validation and for the designer. */
    public static final Set<String> FUNCTIONS;
    static {
        Set<String> names = new TreeSet<>();
        for (Method method : Functions.class.getDeclaredMethods())
            if (Modifier.isPublic(method.getModifiers()) && Modifier.isStatic(method.getModifiers())) names.add(method.getName());
        FUNCTIONS = Collections.unmodifiableSet(names);
    }

    /** Only the functions of {@link Functions} and reading a map entry are allowed; everything else is denied. */
    private static final JexlPermissions PERMISSIONS = new JexlPermissions() {
        @Override public boolean allow(Package pack) { return true; }
        @Override public boolean allow(Class<?> clazz) { return clazz == Functions.class || Map.class.isAssignableFrom(clazz); }
        @Override public boolean allow(Constructor<?> constructor) { return false; }
        @Override public boolean allow(Field field) { return false; }
        @Override public boolean allow(Method method) {
            Class<?> owner = method.getDeclaringClass();
            if (owner == Functions.class) return Modifier.isStatic(method.getModifiers());
            return Map.class.isAssignableFrom(owner) && !Modifier.isStatic(method.getModifiers())
                    && Set.of("get", "containsKey", "size", "isEmpty").contains(method.getName());
        }
        @Override public JexlPermissions compose(String... src) { return this; }
    };

    private static final JexlEngine ENGINE;
    static {
        Map<String, Object> namespaces = new HashMap<>();
        namespaces.put(null, Functions.class); // today() rather than fn:today()
        JexlFeatures features = new JexlFeatures().loops(false).sideEffect(false).sideEffectGlobal(false).newInstance(false)
                .lambda(false).script(false).pragma(false).importPragma(false).annotation(false).register(false).localVar(false);
        ENGINE = new JexlBuilder().permissions(PERMISSIONS).features(features).namespaces(namespaces)
                .arithmetic(new Arithmetic()).strict(false).safe(true).silent(false).cache(1024).create();
    }

    private Expressions() {}

    /**
     * Strict arithmetic (a division by zero or a missing operand is an error rather than 0) where a numeric
     * text plus a number is a sum: inputs are texts, and {@code inputs.annee + 1} must give 2027.
     */
    static final class Arithmetic extends JexlArithmetic {
        Arithmetic() { super(true); }

        @Override protected JexlArithmetic createWithOptions(boolean strict, java.math.MathContext context, int scale) { return this; }

        @Override public Object add(Object left, Object right) {
            if (left instanceof String text && right instanceof Number && numeric(text)) left = Functions.number(text);
            else if (right instanceof String text && left instanceof Number && numeric(text)) right = Functions.number(text);
            return super.add(left, right);
        }

        private static boolean numeric(String text) { return text.strip().matches("[+-]?\\d+(\\.\\d+)?"); }
    }

    // ------------------------------------------------------------------ templates (ƒx fields)

    /** Replaces every {@code ${...}} expression of a text by its value. */
    public static String render(String text, Map<String, String> inputs, String item, String executionId) {
        if (text == null || !text.contains("${")) return text;
        StringBuilder result = new StringBuilder();
        for (Segment segment : segments(text)) {
            if (segment.literal()) { result.append(segment.text()); continue; }
            String body = segment.text();
            Matcher legacy = LEGACY.matcher(body);
            if (legacy.matches()) {
                result.append(legacy.group(1) != null ? inputs.getOrDefault(legacy.group(1), "")
                        : body.equals("item") ? Objects.toString(item, "") : Objects.toString(executionId, ""));
            } else if (!intended(body)) {
                result.append("${").append(body).append('}');
            } else {
                result.append(display(evaluate("Expression « ${" + body + "} »", body, context(inputs, item, executionId))));
            }
        }
        return result.toString();
    }

    /** Whether a text holds at least one expression (an encrypted password field must not contain any). */
    public static boolean hasExpression(String text) {
        if (text == null || !text.contains("${")) return false;
        return segments(text).stream().anyMatch(s -> !s.literal() && (LEGACY.matcher(s.text()).matches() || intended(s.text())));
    }

    /** Checks the expressions of a text when a workflow is saved. */
    public static void checkTemplate(String text) {
        if (text == null || !text.contains("${")) return;
        for (Segment segment : segments(text)) {
            if (segment.literal() || LEGACY.matcher(segment.text()).matches() || !intended(segment.text())) continue;
            check("${" + segment.text() + "}", segment.text(), TEMPLATE_VARIABLES);
        }
    }

    // ------------------------------------------------------------------ conditions

    /** Whether a task runs. Blank: always. */
    public static boolean test(String condition, Map<String, String> inputs, String executionId) {
        if (condition == null || condition.isBlank()) return true;
        Matcher legacy = legacyCondition(condition);
        if (legacy != null) return Objects.equals(inputs.get(legacy.group(1)), legacy.group(2));
        Object value = evaluate("Condition « " + condition + " »", unwrap(condition), context(inputs, null, executionId));
        if (value instanceof Boolean result) return result;
        throw new ExpressionException("Condition « " + condition + " » : le résultat doit être vrai ou faux, pas « " + display(value) + " »");
    }

    /** Checks a condition when a workflow is saved. */
    public static void checkCondition(String condition) {
        if (condition == null || condition.isBlank() || legacyCondition(condition) != null) return;
        check("Condition « " + condition + " »", unwrap(condition), CONDITION_VARIABLES);
    }

    /**
     * The former syntax {@code inputs.x == value} compared with the text {@code value}: it keeps that meaning as
     * long as the value has no quote, parenthesis or operator, and is not itself a variable.
     */
    private static Matcher legacyCondition(String condition) {
        Matcher matcher = LEGACY_CONDITION.matcher(condition.strip());
        if (!matcher.matches()) return null;
        String value = matcher.group(2);
        if (value.chars().anyMatch(c -> "'\"()&|=!<>?:[]{}".indexOf(c) >= 0) || CONTEXT.matcher(value).lookingAt()) return null;
        return matcher;
    }

    /** {@code ${a == b}} is accepted as a condition and read as {@code a == b}. */
    private static String unwrap(String condition) {
        String text = condition.strip();
        if (text.startsWith("${") && text.endsWith("}")) {
            List<Segment> segments = segments(text);
            if (segments.size() == 1 && !segments.getFirst().literal()) return segments.getFirst().text();
        }
        return text;
    }

    // ------------------------------------------------------------------ evaluation

    private static Map<String, Object> context(Map<String, String> inputs, String item, String executionId) {
        Map<String, Object> context = new HashMap<>();
        context.put("inputs", Collections.unmodifiableMap(new HashMap<>(inputs == null ? Map.of() : inputs)));
        context.put("item", item);
        Map<String, Object> execution = new HashMap<>();
        execution.put("id", executionId);
        context.put("execution", Collections.unmodifiableMap(execution));
        return context;
    }

    private static Object evaluate(String label, String expression, Map<String, Object> variables) {
        JexlExpression compiled;
        try {
            compiled = compile(expression);
        } catch (ExpressionException e) {
            throw new ExpressionException(label + " : " + e.getMessage().replaceFirst("^Expression « .* » : ", ""));
        }
        try {
            return compiled.evaluate(new MapContext(variables));
        } catch (JexlException e) {
            throw new ExpressionException(label + " : " + reason(e));
        } catch (RuntimeException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new ExpressionException(label + " : " + cause.getMessage());
        }
    }

    private static JexlExpression compile(String expression) {
        if (expression.length() > MAX_LENGTH) throw new ExpressionException("Expression limitée à " + MAX_LENGTH + " caractères");
        try {
            return ENGINE.createExpression(expression);
        } catch (JexlException e) {
            throw new ExpressionException("Expression « " + expression + " » : " + reason(e));
        }
    }

    private static String reason(JexlException e) {
        Throwable cause = e.getCause();
        if (cause instanceof Functions.FunctionException || cause instanceof DateTimeException) return cause.getMessage();
        if (cause instanceof ArithmeticException) return "calcul impossible (division par zéro ?)";
        String message = e.getMessage(), detail = "";
        int space = message == null ? -1 : message.indexOf(' ');
        if (space >= 0) detail = " (" + message.substring(space + 1).strip() + ")";
        if (e instanceof JexlException.Parsing || e instanceof JexlException.Feature || e instanceof JexlException.Ambiguous) return "syntaxe invalide" + detail;
        if (cause instanceof IllegalArgumentException) return cause.getMessage();
        return "calcul impossible" + detail;
    }

    private static void check(String label, String expression, Set<String> allowedVariables) {
        JexlScript script;
        try {
            if (expression.length() > MAX_LENGTH) throw new ExpressionException(label + " : " + MAX_LENGTH + " caractères maximum");
            compile(expression);
            script = ENGINE.createScript(expression);
        } catch (ExpressionException e) {
            throw new ExpressionException(e.getMessage().startsWith("Expression") ? e.getMessage() : label + " : " + e.getMessage());
        } catch (JexlException e) {
            throw new ExpressionException(label + " : " + reason(e));
        }
        for (List<String> path : script.getVariables()) {
            String root = path.getFirst();
            if (!allowedVariables.contains(root))
                throw new ExpressionException(label + " : variable inconnue « " + root + " ». Utilisez " + String.join(", ", new TreeSet<>(allowedVariables))
                        + (root.equals("item") ? " (item n'existe pas dans une condition)" : "") + ", ou mettez le texte entre guillemets");
            if (root.equals("execution") && (path.size() != 2 || !path.get(1).equals("id")))
                throw new ExpressionException(label + " : seul execution.id est disponible");
        }
        String code = STRING.matcher(expression).replaceAll("''");
        Matcher method = METHOD_CALL.matcher(code);
        if (method.find())
            throw new ExpressionException(label + " : les appels de méthode (." + method.group(1) + "(…)) ne sont pas autorisés, utilisez les fonctions, par exemple "
                    + method.group(1) + "(valeur)");
        Matcher call = CALL.matcher(code);
        while (call.find()) {
            String name = call.group(1);
            if (!FUNCTIONS.contains(name) && !BUILTINS.contains(name) && !Set.of("and", "or", "not").contains(name))
                throw new ExpressionException(label + " : fonction inconnue « " + name + " »");
        }
    }

    /** A {@code ${...}} is an expression when it reads a variable of the execution or calls a function; anything else is text. */
    private static boolean intended(String body) {
        String code = STRING.matcher(body).replaceAll("''");
        return CONTEXT.matcher(code).find() || CALL.matcher(code).find();
    }

    /** Text of a value inserted in a field. */
    static String display(Object value) {
        if (value == null) return "";
        if (value instanceof Double || value instanceof Float) {
            double number = ((Number) value).doubleValue();
            if (number == Math.rint(number) && !Double.isInfinite(number) && Math.abs(number) < 1e15) return Long.toString((long) number);
            return BigDecimal.valueOf(number).stripTrailingZeros().toPlainString();
        }
        if (value instanceof BigDecimal decimal) return decimal.stripTrailingZeros().toPlainString();
        if (value instanceof LocalDateTime time) return time.truncatedTo(ChronoUnit.SECONDS).toString();
        return value.toString();
    }

    // ------------------------------------------------------------------ ${...} scanning

    private record Segment(String text, boolean literal) {}

    /** Splits a text into literal parts and {@code ${...}} bodies; braces inside quotes and nested braces are honoured. */
    private static List<Segment> segments(String text) {
        List<Segment> segments = new ArrayList<>();
        StringBuilder literal = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            int start = text.indexOf("${", i);
            if (start < 0) { literal.append(text, i, text.length()); break; }
            int end = closing(text, start + 2);
            if (end < 0) { literal.append(text, i, text.length()); break; }
            literal.append(text, i, start);
            if (!literal.isEmpty()) { segments.add(new Segment(literal.toString(), true)); literal.setLength(0); }
            segments.add(new Segment(text.substring(start + 2, end), false));
            i = end + 1;
        }
        if (!literal.isEmpty()) segments.add(new Segment(literal.toString(), true));
        return segments;
    }

    private static int closing(String text, int from) {
        int depth = 1;
        char quote = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------------ functions

    /**
     * The only functions an expression can call. Dates use the server's time zone; {@code format} uses
     * {@link DateTimeFormatter} patterns (yyyy, MM, dd, HH, mm, ss, EEEE, MMMM…), in French by default.
     */
    public static final class Functions {
        static final class FunctionException extends IllegalArgumentException {
            FunctionException(String message) { super(message); }
        }

        private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        static Clock clock = Clock.systemDefaultZone();

        private Functions() {}

        // dates
        public static LocalDate today() { return LocalDate.now(clock); }
        public static LocalDateTime now() { return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS); }
        public static Temporal date(Object text) { return temporal(text, "date"); }
        public static Temporal date(Object text, Object pattern) {
            String value = string(text), format = string(pattern);
            try {
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern(format, Locale.FRENCH);
                var parsed = formatter.parseBest(value, LocalDateTime::from, LocalDate::from);
                return (Temporal) parsed;
            } catch (DateTimeParseException e) {
                throw new FunctionException("date('" + value + "', '" + format + "') : la date ne correspond pas au modèle");
            } catch (IllegalArgumentException e) {
                throw new FunctionException("modèle de date invalide « " + format + " »");
            }
        }
        public static String format(Object value, Object pattern) { return format(value, pattern, "fr"); }
        public static String format(Object value, Object pattern, Object language) {
            Temporal temporal = temporal(value, "format");
            String format = string(pattern);
            DateTimeFormatter formatter;
            try { formatter = DateTimeFormatter.ofPattern(format, Locale.forLanguageTag(string(language))); }
            catch (IllegalArgumentException e) { throw new FunctionException("modèle de date invalide « " + format + " »"); }
            try { return formatter.format(temporal); }
            catch (DateTimeException e) { throw new FunctionException("le modèle « " + format + " » demande une heure : utilisez now() plutôt que today()"); }
        }

        public static Temporal plusYears(Object value, Object amount) { return plus(value, amount, ChronoUnit.YEARS); }
        public static Temporal plusMonths(Object value, Object amount) { return plus(value, amount, ChronoUnit.MONTHS); }
        public static Temporal plusWeeks(Object value, Object amount) { return plus(value, amount, ChronoUnit.WEEKS); }
        public static Temporal plusDays(Object value, Object amount) { return plus(value, amount, ChronoUnit.DAYS); }
        public static Temporal plusHours(Object value, Object amount) { return plus(value, amount, ChronoUnit.HOURS); }
        public static Temporal plusMinutes(Object value, Object amount) { return plus(value, amount, ChronoUnit.MINUTES); }
        public static Temporal plusSeconds(Object value, Object amount) { return plus(value, amount, ChronoUnit.SECONDS); }
        public static Temporal minusYears(Object value, Object amount) { return plus(value, -number(amount, "minusYears"), ChronoUnit.YEARS); }
        public static Temporal minusMonths(Object value, Object amount) { return plus(value, -number(amount, "minusMonths"), ChronoUnit.MONTHS); }
        public static Temporal minusWeeks(Object value, Object amount) { return plus(value, -number(amount, "minusWeeks"), ChronoUnit.WEEKS); }
        public static Temporal minusDays(Object value, Object amount) { return plus(value, -number(amount, "minusDays"), ChronoUnit.DAYS); }
        public static Temporal minusHours(Object value, Object amount) { return plus(value, -number(amount, "minusHours"), ChronoUnit.HOURS); }
        public static Temporal minusMinutes(Object value, Object amount) { return plus(value, -number(amount, "minusMinutes"), ChronoUnit.MINUTES); }
        public static Temporal minusSeconds(Object value, Object amount) { return plus(value, -number(amount, "minusSeconds"), ChronoUnit.SECONDS); }

        public static int year(Object value) { return localDate(value, "year").getYear(); }
        public static int month(Object value) { return localDate(value, "month").getMonthValue(); }
        public static int day(Object value) { return localDate(value, "day").getDayOfMonth(); }
        public static int dayOfYear(Object value) { return localDate(value, "dayOfYear").getDayOfYear(); }
        public static int hour(Object value) { return localDateTime(value, "hour").getHour(); }
        public static int minute(Object value) { return localDateTime(value, "minute").getMinute(); }
        /** MONDAY … SUNDAY. */
        public static String dayOfWeek(Object value) { return localDate(value, "dayOfWeek").getDayOfWeek().name(); }
        /** 1 (Monday) … 7 (Sunday). */
        public static int weekday(Object value) { return localDate(value, "weekday").getDayOfWeek().getValue(); }
        public static LocalDate firstDayOfMonth(Object value) { return localDate(value, "firstDayOfMonth").with(TemporalAdjusters.firstDayOfMonth()); }
        public static LocalDate lastDayOfMonth(Object value) { return localDate(value, "lastDayOfMonth").with(TemporalAdjusters.lastDayOfMonth()); }
        public static long daysBetween(Object from, Object to) { return ChronoUnit.DAYS.between(localDate(from, "daysBetween"), localDate(to, "daysBetween")); }

        // text and numbers
        public static String upper(Object value) { return string(value).toUpperCase(Locale.ROOT); }
        public static String lower(Object value) { return string(value).toLowerCase(Locale.ROOT); }
        public static String trim(Object value) { return string(value).strip(); }
        public static String replace(Object value, Object target, Object replacement) { return string(value).replace(string(target), string(replacement)); }
        public static String substring(Object value, Object start) { String s = string(value); return s.substring(bound(start, s, "substring")); }
        public static String substring(Object value, Object start, Object end) {
            String s = string(value);
            int from = bound(start, s, "substring"), to = bound(end, s, "substring");
            return from <= to ? s.substring(from, to) : "";
        }
        public static String padLeft(Object value, Object length) { return padLeft(value, length, "0"); }
        public static String padLeft(Object value, Object length, Object padding) {
            String s = string(value), pad = string(padding);
            long size = number(length, "padLeft");
            if (pad.length() != 1 || size > 200) throw new FunctionException("padLeft : un seul caractère de remplissage, longueur 200 maximum");
            return pad.repeat((int) Math.max(0, size - s.length())) + s;
        }
        public static Number number(Object value) {
            if (value instanceof Number n) return n;
            String text = string(value).strip();
            try { return text.matches("[+-]?\\d{1,18}") ? Long.parseLong(text) : new BigDecimal(text); }
            catch (NumberFormatException e) { throw new FunctionException("number : « " + text + " » n'est pas un nombre"); }
        }
        /** The value as one argument of the server's shell (sh on Linux, best effort with cmd.exe on Windows). */
        public static String quote(Object value) {
            String s = string(value);
            if (!WINDOWS) return "'" + s.replace("'", "'\\''") + "'";
            return "\"" + s.replace("\"", "\"\"").replace("%", "\"^%\"").replace("!", "\"^!\"") + "\"";
        }

        // helpers
        private static String string(Object value) { return value == null ? "" : display(value); }

        private static long number(Object value, String function) {
            if (value instanceof Number n) return n.longValue();
            try { return Long.parseLong(string(value).strip()); }
            catch (NumberFormatException e) { throw new FunctionException(function + " : « " + string(value) + " » n'est pas un nombre entier"); }
        }

        private static int bound(Object value, String text, String function) {
            long index = number(value, function);
            return (int) Math.max(0, Math.min(text.length(), index < 0 ? text.length() + index : index));
        }

        private static Temporal plus(Object value, Object amount, ChronoUnit unit) {
            return plus(value, number(amount, "plus" + unit), unit);
        }

        private static Temporal plus(Object value, long amount, ChronoUnit unit) {
            Temporal temporal = temporal(value, "plus");
            if (temporal instanceof LocalDate day && unit.isTimeBased()) temporal = day.atStartOfDay();
            return temporal.plus(amount, unit);
        }

        private static Temporal temporal(Object value, String function) {
            if (value instanceof LocalDate || value instanceof LocalDateTime) return (Temporal) value;
            if (value == null || value.toString().isBlank()) throw new FunctionException(function + " : date manquante");
            String text = value.toString().strip();
            try {
                return text.length() <= 10 ? LocalDate.parse(text) : LocalDateTime.parse(text.replace(' ', 'T'));
            } catch (DateTimeParseException e) {
                throw new FunctionException(function + " : « " + text + " » n'est pas une date (aaaa-mm-jj ou aaaa-mm-jjThh:mm:ss)");
            }
        }

        private static LocalDate localDate(Object value, String function) {
            Temporal temporal = temporal(value, function);
            return temporal instanceof LocalDateTime time ? time.toLocalDate() : (LocalDate) temporal;
        }

        private static LocalDateTime localDateTime(Object value, String function) {
            Temporal temporal = temporal(value, function);
            return temporal instanceof LocalDate day ? day.atStartOfDay() : (LocalDateTime) temporal;
        }
    }
}
