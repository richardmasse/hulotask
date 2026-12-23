package io.hulotask.server.schedule;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
class ScheduleDefinitionTest {
    ScheduleDefinition schedule(){var s=new ScheduleDefinition();s.id="calendar";s.name="Calendar";s.zoneId="Europe/Paris";s.startDate=LocalDate.of(2026,1,1);return s;}
    @Test void weeklyIntervalAnchorsOnStartWeek(){var s=schedule();s.periodicity="WEEKLY";s.everyWeeks=2;s.weekdays="1,3";s.validate();assertThat(s.next(Instant.parse("2026-01-05T00:00:00Z"))).isEqualTo(Instant.parse("2026-01-12T08:00:00Z"));}
    @Test void monthlyDaySkipsShortMonthsAndRespectsInterval(){var s=schedule();s.periodicity="MONTHLY";s.monthDay=31;s.everyMonths=2;assertThat(s.next(Instant.parse("2026-01-31T08:00:00Z"))).isEqualTo(Instant.parse("2026-03-31T07:00:00Z"));}
    @Test void monthlyLastWorkdayAndFifthMonday(){var s=schedule();s.periodicity="MONTHLY";s.monthlyMode="ORDINAL";s.ordinal="LAST";s.daySelector="WORKDAY";assertThat(s.next(Instant.parse("2026-02-01T00:00:00Z"))).isEqualTo(Instant.parse("2026-02-27T08:00:00Z"));s.ordinal="FIFTH";s.daySelector="1";assertThat(s.next(Instant.parse("2026-02-01T00:00:00Z"))).isEqualTo(Instant.parse("2026-03-30T07:00:00Z"));}
    @Test void repeatBoundariesAreInclusiveAndEndDateStops(){var s=schedule();s.dailyMode="REPEAT";s.intervalUnit="MINUTE";s.intervalValue=15;s.windowStart=LocalTime.of(9,0);s.windowEnd=LocalTime.of(9,30);s.endDate=s.startDate;assertThat(s.next(Instant.parse("2026-01-01T08:15:00Z"))).isEqualTo(Instant.parse("2026-01-01T08:30:00Z"));assertThat(s.next(Instant.parse("2026-01-01T08:30:00Z"))).isNull();}
    @Test void springDstSkipsMissingRepeatTime(){var s=schedule();s.dailyMode="REPEAT";s.intervalUnit="MINUTE";s.intervalValue=30;s.windowStart=LocalTime.of(1,30);s.windowEnd=LocalTime.of(3,30);assertThat(s.next(Instant.parse("2026-03-29T00:30:00Z"))).isEqualTo(Instant.parse("2026-03-29T01:00:00Z"));}
    @Test void cronHonorsZoneAndCalendarDuration(){var s=schedule();s.kind="CRON";s.cron="0 9 * * MON-FRI";s.startDate=LocalDate.of(2026,3,30);s.endDate=s.startDate;s.validate();assertThat(s.next(Instant.parse("2026-03-28T00:00:00Z"))).isEqualTo(Instant.parse("2026-03-30T07:00:00Z"));s.cron="0 0 9 * * MON-FRI";assertThat(s.next(Instant.parse("2026-03-28T00:00:00Z"))).isEqualTo(Instant.parse("2026-03-30T07:00:00Z"));assertThat(s.next(Instant.parse("2026-03-30T07:00:00Z"))).isNull();}
    private Instant quartz(String cron,String after){var s=schedule();s.kind="QUARTZ";s.cron=cron;s.validate();return s.next(Instant.parse(after));}
    @Test void quartzSyntax(){
        assertThat(quartz("0 0 9 ? * 2","2026-01-01T00:00:00Z")).isEqualTo(Instant.parse("2026-01-05T08:00:00Z")); // 2 = Monday in Quartz
        assertThat(quartz("0 0 9 ? * MON-FRI","2026-01-03T00:00:00Z")).isEqualTo(Instant.parse("2026-01-05T08:00:00Z"));
        assertThat(quartz("0 0 18 LW * ?","2026-01-01T00:00:00Z")).isEqualTo(Instant.parse("2026-01-30T17:00:00Z"));
        assertThat(quartz("0 30 8 ? * 6#3","2026-01-01T00:00:00Z")).isEqualTo(Instant.parse("2026-01-16T07:30:00Z"));
        assertThat(quartz("0 0/15 8-18 ? * *","2026-07-01T06:00:00Z")).isEqualTo(Instant.parse("2026-07-01T06:15:00Z"));
        assertThat(quartz("0 0 12 1 1 ? 2028","2026-01-01T00:00:00Z")).isEqualTo(Instant.parse("2028-01-01T11:00:00Z"));
        assertThat(quartz("0 0 12 1 1 ? 2020","2026-01-01T00:00:00Z")).isNull();
        assertThatThrownBy(()->quartz("0 9 * * MON-FRI","2026-01-01T00:00:00Z")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Quartz");
        assertThatThrownBy(()->quartz("0 0 9 * * *","2026-01-01T00:00:00Z")).hasMessageContaining("Quartz");
    }
    @Test void quartzHonorsDuration(){var s=schedule();s.kind="QUARTZ";s.cron="0 0 9 * * ?";s.startDate=LocalDate.of(2026,3,30);s.endDate=s.startDate;assertThat(s.next(Instant.parse("2026-03-01T00:00:00Z"))).isEqualTo(Instant.parse("2026-03-30T07:00:00Z"));assertThat(s.next(Instant.parse("2026-03-30T07:00:00Z"))).isNull();}
    @Test void onceDoesNotRepeatAndRejectsInvalidDefinitions(){var s=schedule();s.kind="ONCE";assertThat(s.next(Instant.parse("2026-01-01T08:00:00Z"))).isNull();s.kind="PERIODIC";s.weekdays="";assertThatThrownBy(s::validate).hasMessageContaining("jour");s.weekdays="1";s.windowEnd=LocalTime.of(8,0);assertThatThrownBy(s::validate).hasMessageContaining("fin");}
}
