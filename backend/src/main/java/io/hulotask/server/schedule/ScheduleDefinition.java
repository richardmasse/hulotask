package io.hulotask.server.schedule;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import java.time.*;
import java.util.*;
import org.springframework.scheduling.support.CronExpression;

/** Reusable calendar definition, shared by every namespace. All calendar fields use the chosen IANA time zone. */
@Entity
public class ScheduleDefinition {
    @Id public String id;
    /** Schedules had a namespace: a client still sending one is refused rather than overwriting the shared schedule of the same id. */
    @Transient @JsonProperty(access=JsonProperty.Access.WRITE_ONLY) public String namespace;
    public String name;
    public String kind="PERIODIC", zoneId="Europe/Paris", cron;
    public boolean enabled=true;
    public LocalDate startDate=LocalDate.now(), endDate;
    public String periodicity="DAILY";
    public int everyWeeks=1;
    /** ISO weekdays, comma separated (Monday=1). */
    public String weekdays="1,2,3,4,5";
    public String monthlyMode="DAY";
    public int monthDay=1, everyMonths=1;
    public String ordinal="FIRST", daySelector="1";
    public String dailyMode="ONCE";
    public LocalTime atTime=LocalTime.of(9,0), windowStart=LocalTime.of(9,0), windowEnd=LocalTime.of(18,0);
    public int intervalValue=1;
    public String intervalUnit="HOUR";
    public Instant updatedAt;
    @Version public long version;

    public void validate() {
        if(namespace!=null && !namespace.isBlank() && !namespace.equals("default")) bad("Les planifications sont communes à tous les namespaces : retirez le champ namespace");
        if(id==null || !id.matches("[a-zA-Z0-9_-]{1,80}")) bad("Identifiant de planification invalide");
        if(name==null || name.isBlank() || name.length()>200) bad("Nom requis (200 caractères maximum)");
        if(zoneId==null || kind==null)bad("Type et fuseau horaire requis");
        try{ZoneId.of(zoneId);}catch(DateTimeException e){bad("Fuseau horaire inconnu : "+zoneId);}
        if(!List.of("CRON","QUARTZ","ONCE","PERIODIC","STARTUP").contains(kind)) bad("Type de planification invalide");
        if(startDate==null || (endDate!=null && endDate.isBefore(startDate))) bad("Dates de durée invalides");
        if(kind.equals("CRON")) {if(cron==null)bad("Expression cron requise");cronExpression();return;}
        if(kind.equals("QUARTZ")) {if(cron==null||cron.isBlank()||cron.length()>200)bad("Expression Quartz requise (200 caractères maximum)");quartzExpression();return;}
        if(kind.equals("STARTUP"))return;
        if(atTime==null)bad("Heure requise");
        if(kind.equals("ONCE"))return;
        if(periodicity==null || monthlyMode==null || ordinal==null || daySelector==null || dailyMode==null || intervalUnit==null)bad("Champs de fréquence requis");
        if(!List.of("DAILY","WEEKLY","MONTHLY").contains(periodicity))bad("Périodicité invalide");
        if(everyWeeks<1 || everyWeeks>520 || everyMonths<1 || everyMonths>120 || monthDay<1 || monthDay>31)bad("Intervalles ou jour du mois invalides");
        if(!List.of("DAY","ORDINAL").contains(monthlyMode))bad("Mode mensuel invalide");
        if(!List.of("FIRST","SECOND","THIRD","FOURTH","FIFTH","LAST").contains(ordinal))bad("Rang mensuel invalide");
        if(!List.of("1","2","3","4","5","6","7","DAY","WORKDAY","WEEKEND").contains(daySelector))bad("Sélecteur de jour invalide");
        if(weekdays==null || !weekdays.matches("[1-7](,[1-7])*"))bad("Choisir au moins un jour de semaine");
        if(!List.of("ONCE","REPEAT").contains(dailyMode))bad("Fréquence quotidienne invalide");
        if(intervalValue<1 || intervalValue>86400 || !List.of("HOUR","MINUTE","SECOND").contains(intervalUnit))bad("Intervalle quotidien invalide");
        if(windowStart==null || windowEnd==null || windowEnd.isBefore(windowStart))bad("La fin quotidienne doit suivre le début");
    }
    private static void bad(String message){throw new IllegalArgumentException(message);}
    private CronExpression cronExpression(){String expression=cron.trim();if(expression.split("\\s+").length==5)expression="0 "+expression;return CronExpression.parse(expression);}
    /** Quartz syntax: six or seven fields, 1=SUN … 7=SAT, {@code ?} in one of the two day fields. */
    private org.quartz.CronExpression quartzExpression(){
        try{var expression=new org.quartz.CronExpression(cron.trim());expression.setTimeZone(TimeZone.getTimeZone(ZoneId.of(zoneId)));return expression;}
        catch(java.text.ParseException|RuntimeException e){bad("Expression Quartz invalide : "+e.getMessage());return null;}
    }
    public boolean activeOn(LocalDate day){return !day.isBefore(startDate) && (endDate==null || !day.isAfter(endDate));}
    public Instant next(Instant after) {
        ZoneId zone=ZoneId.of(zoneId);
        if(kind.equals("STARTUP"))return null;
        if(kind.equals("ONCE")){Instant time=startDate.atTime(atTime).atZone(zone).toInstant();return time.isAfter(after)?time:null;}
        if(kind.equals("CRON")){
            Instant boundary=startDate.atStartOfDay(zone).toInstant().minusNanos(1);
            ZonedDateTime next=cronExpression().next((after.isBefore(boundary)?boundary:after).atZone(zone));
            return next!=null && activeOn(next.toLocalDate())?next.toInstant():null;
        }
        if(kind.equals("QUARTZ")){
            Instant boundary=startDate.atStartOfDay(zone).toInstant().minusMillis(1);
            Date next=quartzExpression().getNextValidTimeAfter(Date.from(after.isBefore(boundary)?boundary:after));
            return next!=null && activeOn(next.toInstant().atZone(zone).toLocalDate())?next.toInstant():null;
        }
        LocalDate day=after.atZone(zone).toLocalDate();if(day.isBefore(startDate))day=startDate;
        // Gregorian calendars repeat every 400 years; the largest supported month interval is ten years.
        LocalDate horizon=day.plusYears(400);if(endDate!=null && endDate.isBefore(horizon))horizon=endDate;
        for(;!day.isAfter(horizon);day=day.plusDays(1)){
            if(!matches(day))continue;
            if(dailyMode.equals("ONCE")){Instant candidate=day.atTime(atTime).atZone(zone).toInstant();if(candidate.isAfter(after))return candidate;}
            else {
                long seconds=(long)intervalValue*(intervalUnit.equals("HOUR")?3600:intervalUnit.equals("MINUTE")?60:1);
                // Work in local wall-clock time, skipping nonexistent times and duplicate instants at DST transitions.
                LocalDateTime start=day.atTime(windowStart), end=day.atTime(windowEnd);
                long elapsed=java.time.temporal.ChronoUnit.SECONDS.between(start,after.atZone(zone).toLocalDateTime());
                long index=Math.max(0,Math.floorDiv(elapsed,seconds));
                for(LocalDateTime time=start.plusSeconds(index*seconds);!time.isAfter(end);time=time.plusSeconds(seconds)){
                    if(zone.getRules().getValidOffsets(time).isEmpty())continue;
                    Instant candidate=time.atZone(zone).toInstant();if(candidate.isAfter(after))return candidate;
                }
            }
        }
        return null;
    }
    boolean matches(LocalDate day){
        if(!activeOn(day))return false;
        if(periodicity.equals("DAILY"))return true;
        if(periodicity.equals("WEEKLY")){
            LocalDate anchor=startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            long weeks=java.time.temporal.ChronoUnit.WEEKS.between(anchor,day.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
            return weeks%everyWeeks==0 && Arrays.asList(weekdays.split(",")).contains(""+day.getDayOfWeek().getValue());
        }
        long months=java.time.temporal.ChronoUnit.MONTHS.between(YearMonth.from(startDate),YearMonth.from(day));
        if(months%everyMonths!=0)return false;
        if(monthlyMode.equals("DAY"))return day.getDayOfMonth()==monthDay;
        List<LocalDate> matching=new ArrayList<>();
        for(int d=1;d<=day.lengthOfMonth();d++){LocalDate date=day.withDayOfMonth(d);int weekday=date.getDayOfWeek().getValue();
            if(daySelector.equals("DAY") || daySelector.equals("WORKDAY") && weekday<=5 || daySelector.equals("WEEKEND") && weekday>=6 || daySelector.equals(""+weekday))matching.add(date);}
        int index=ordinal.equals("LAST")?matching.size()-1:List.of("FIRST","SECOND","THIRD","FOURTH","FIFTH").indexOf(ordinal);
        return index>=0 && index<matching.size() && matching.get(index).equals(day);
    }
}
