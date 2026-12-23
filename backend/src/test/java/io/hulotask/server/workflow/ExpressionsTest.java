package io.hulotask.server.workflow;

import static org.assertj.core.api.Assertions.*;

import java.time.*;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ExpressionsTest {
    private static final Map<String, String> INPUTS = Map.of("annee", "2026", "env", "prod", "nom", "o'brien");

    @BeforeEach void fixTheClock() {
        Expressions.Functions.clock = Clock.fixed(LocalDateTime.of(2026, 12, 21, 8, 30, 15).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
    }
    @AfterEach void restoreTheClock() { Expressions.Functions.clock = Clock.systemDefaultZone(); }

    private static String render(String text) { return Expressions.render(text, INPUTS, "2", "run-1"); }
    private static boolean test(String condition) { return Expressions.test(condition, INPUTS, "run-1"); }

    @Test void formerPlaceholdersKeepTheirBehaviour() {
        assertThat(render("echo ${item} ${inputs.env} ${execution.id} [${inputs.absent}]")).isEqualTo("echo 2 prod run-1 []");
        assertThat(Expressions.render("${inputs.my-input}", Map.of("my-input", "x"), null, "r")).isEqualTo("x");
        assertThat(Expressions.render("[${item}]", INPUTS, null, "r")).isEqualTo("[]");
    }

    @Test void textThatIsNotAnExpressionIsKept() {
        assertThat(render("echo ${HOME} ${PATH:-/bin} ${#list[@]} ${1} $HOME %TEMP%")).isEqualTo("echo ${HOME} ${PATH:-/bin} ${#list[@]} ${1} $HOME %TEMP%");
        assertThat(render("unterminated ${inputs.env")).isEqualTo("unterminated ${inputs.env");
        assertThat(Expressions.hasExpression("${HOME}")).isFalse();
        assertThat(Expressions.hasExpression("p@ss${word")).isFalse();
        assertThat(Expressions.hasExpression("${inputs.password}")).isTrue();
        assertThat(Expressions.hasExpression("${upper('x')}")).isTrue();
    }

    @Test void computesValues() {
        assertThat(render("${inputs.annee + 1}")).isEqualTo("2027");
        assertThat(render("${inputs.annee - 1}-${inputs.annee * 2}")).isEqualTo("2025-4052");
        assertThat(render("${number(inputs.annee) / 4} ${inputs.annee / 4.0} ${inputs.annee % 7}")).isEqualTo("506 506.5 3");
        assertThat(render("${inputs.env == 'prod' ? 'P' : 'T'}")).isEqualTo("P");
        assertThat(render("${'env-' + upper(inputs.env)}")).isEqualTo("env-PROD");
        assertThat(render("${inputs.absent ?? 'défaut'}")).isEqualTo("défaut");
        assertThat(render("${padLeft(item, 3)}")).isEqualTo("002");
        assertThat(render("${substring(inputs.env, 0, 2)}${replace(inputs.env, 'o', '0')}")).isEqualTo("prpr0d");
        assertThat(render("${upper('a}')}")).isEqualTo("A}");
        assertThat(render("${size(inputs.env)} ${empty(inputs.absent)} ${trim(lower(' AB '))}")).isEqualTo("4 true ab");
    }

    @Test void dateFunctions() {
        assertThat(render("rapport-${format(today(), 'yyyy-MM-dd')}.csv")).isEqualTo("rapport-2026-12-21.csv");
        assertThat(render("${today()}|${now()}")).isEqualTo("2026-12-21|2026-12-21T08:30:15");
        assertThat(render("${format(plusDays(today(), -1), 'yyyyMMdd')}")).isEqualTo("20261220");
        assertThat(render("${plusMonths(today(), 2)} ${plusYears(today(), 1)} ${plusWeeks(today(), 1)}")).isEqualTo("2027-02-21 2027-12-21 2026-12-28");
        assertThat(render("${minusMonths(today(), 12)} ${minusDays('2026-03-01', 1)}")).isEqualTo("2025-12-21 2026-02-28");
        assertThat(render("${format(plusHours(now(), 2), 'HH:mm')} ${plusMinutes(today(), 90)}")).isEqualTo("10:30 2026-12-21T01:30");
        assertThat(render("${dayOfWeek(today())} ${weekday(today())} ${year(today())} ${month(today())} ${day(today())}")).isEqualTo("MONDAY 1 2026 12 21");
        assertThat(render("${firstDayOfMonth(today())}..${lastDayOfMonth(today())}")).isEqualTo("2026-12-01..2026-12-31");
        assertThat(render("${format(today(), 'EEEE d MMMM yyyy')}")).isEqualTo("lundi 21 décembre 2026");
        assertThat(render("${format(today(), 'MMMM', 'en')}")).isEqualTo("December");
        assertThat(render("${daysBetween(date('01/12/2026', 'dd/MM/yyyy'), today())}")).isEqualTo("20");
        assertThat(render("${format(date(inputs.annee + '-01-31'), 'dd/MM')}")).isEqualTo("31/01");
    }

    @Test void conditions() {
        assertThat(test("inputs.env == 'prod' && inputs.annee != '2025'")).isTrue();
        assertThat(test("inputs.env != 'prod' || inputs.annee > 2000")).isTrue();
        assertThat(test("inputs.env == 'prod' and not(inputs.annee == 2026)")).isFalse();
        assertThat(test("dayOfWeek(today()) == 'MONDAY'")).isTrue();
        assertThat(test("today() > date('2026-12-01')")).isTrue();
        assertThat(test("inputs.env =~ ['prod', 'preprod']")).isTrue();
        assertThat(test("${inputs.env == 'prod'}")).isTrue();
        assertThat(test(null)).isTrue();
        assertThat(test(" ")).isTrue();
    }

    @Test void formerConditionsCompareWithText() {
        assertThat(test("inputs.env == prod")).isTrue();
        assertThat(test("inputs.annee == 2026")).isTrue();
        assertThat(Expressions.test("inputs.when == 2026-12-21", Map.of("when", "2026-12-21"), "r")).isTrue();
        assertThat(Expressions.test("inputs.msg == hello world", Map.of("msg", "hello world"), "r")).isTrue();
        assertThat(test("inputs.env == production")).isFalse();
        assertThat(test("inputs.absent == x")).isFalse();
    }

    @Test void conditionMustBeBoolean() {
        assertThatThrownBy(() -> test("inputs.annee + 1")).isInstanceOf(Expressions.ExpressionException.class).hasMessageContaining("vrai ou faux");
    }

    @Test void validationReportsMistakes() {
        assertThatThrownBy(() -> Expressions.checkTemplate("${format(today(), 'yyyy'}")).hasMessageContaining("syntaxe");
        assertThatThrownBy(() -> Expressions.checkTemplate("${formt(today(), 'yyyy')}")).hasMessageContaining("fonction inconnue « formt »");
        assertThatThrownBy(() -> Expressions.checkTemplate("${inputs.env.toUpperCase()}")).hasMessageContaining("appels de méthode");
        assertThatThrownBy(() -> Expressions.checkTemplate("${inputs.env + HOME}")).hasMessageContaining("variable inconnue « HOME »");
        assertThatThrownBy(() -> Expressions.checkTemplate("${execution.workflow}")).hasMessageContaining("execution.id");
        assertThatThrownBy(() -> Expressions.checkCondition("inputs.env == 'prod' && item == '2'")).hasMessageContaining("item n'existe pas");
        assertThatThrownBy(() -> Expressions.checkCondition("inputs.env = 'prod'")).isInstanceOf(Expressions.ExpressionException.class);
        assertThatCode(() -> {
            Expressions.checkTemplate("cp ${HOME}/a /data/${format(plusDays(today(), -1), 'yyyyMMdd')}/${inputs.env}-${item}");
            Expressions.checkCondition("inputs.env == prod");
            Expressions.checkCondition("inputs.env == 'prod' && dayOfWeek(today()) != 'SUNDAY'");
        }).doesNotThrowAnyException();
    }

    @Test void noJavaIsReachable() {
        String[] attacks = {
                "''.getClass().forName('java.lang.Runtime')", "inputs.getClass()", "inputs.class", "today().getClass()",
                "new('java.io.File', '/')", "x = 1", "inputs.env = 'x'", "var x = 1", "function() { 1 }", "while (true) {}",
                "for (i : [1, 2]) { i }", "#pragma jexl.namespace.r java.lang.Runtime", "inputs.put('env', 'x')",
                "upper.getClass()", "['a'].getClass()", "{'a': 1}.getClass()"};
        for (String attack : attacks) {
            Object result;
            try { result = Expressions.render("${" + attack + "}", INPUTS, "2", "r"); } catch (Expressions.ExpressionException refused) { continue; }
            assertThat(result).as(attack).isIn("", "${" + attack + "}");
        }
        assertThat(INPUTS).containsEntry("env", "prod");
    }

    @Test void errorsAreExplained() {
        assertThatThrownBy(() -> render("${format(today(), 'HH:mm')}")).hasMessageContaining("now()");
        assertThatThrownBy(() -> render("${plusDays(inputs.env, 1)}")).hasMessageContaining("n'est pas une date");
        assertThatThrownBy(() -> render("${inputs.annee / 0}")).hasMessage("Expression « ${inputs.annee / 0} » : calcul impossible (division par zéro ?)");
    }

    @Test void quoteProtectsShellArguments() {
        if (System.getProperty("os.name").toLowerCase().contains("win")) {
            assertThat(render("${quote('a\"b & c')}")).isEqualTo("\"a\"\"b & c\"");
        } else {
            assertThat(render("echo ${quote(inputs.nom)}")).isEqualTo("echo 'o'\\''brien'");
        }
    }
}
