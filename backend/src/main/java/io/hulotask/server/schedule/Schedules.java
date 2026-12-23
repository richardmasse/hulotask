package io.hulotask.server.schedule;

import io.hulotask.server.engine.Engine;
import io.hulotask.server.security.Access;
import io.hulotask.server.security.AppUser;
import io.hulotask.server.security.Role;
import io.hulotask.server.workflow.Workflow;
import java.time.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * The single scheduler. Each tick reads only what is due (indexed {@code next_fire <= now}) for both
 * kinds of schedules: the workflow's own {@code cron} and named schedules bound to workflows.
 * Occurrences are deduplicated by a unique key, so several instances may tick concurrently.
 */
@Service
public class Schedules {
    private static final Logger log = LoggerFactory.getLogger(Schedules.class);
    public final ScheduleRepository definitions;
    public final ScheduleBindingRepository bindings;
    final Engine engine;
    public final TransactionTemplate transactions;

    public Schedules(ScheduleRepository definitions, ScheduleBindingRepository bindings, Engine engine, PlatformTransactionManager manager) {
        this.definitions = definitions; this.bindings = bindings; this.engine = engine; this.transactions = new TransactionTemplate(manager);
    }

    /** Aligns the bindings of a workflow with its {@code scheduleIds}. */
    public void sync(Workflow workflow) {
        List<String> ids = Optional.ofNullable(engine.definitions.parse(workflow.yaml).scheduleIds()).orElse(List.of());
        for (String id : ids) if (!definitions.existsById(id)) throw new IllegalArgumentException("Planification inconnue : " + id);
        for (ScheduleBinding binding : bindings.findByWorkflowId(workflow.id)) if (!ids.contains(binding.scheduleId)) bindings.delete(binding);
        for (String id : ids) {
            String key = workflow.id + ":" + id;
            if (bindings.existsById(key)) continue;
            ScheduleDefinition schedule = definitions.findById(id).orElseThrow();
            ScheduleBinding binding = new ScheduleBinding();
            binding.id = key;
            binding.workflowId = workflow.id;
            binding.scheduleId = id;
            binding.scheduleVersion = schedule.version;
            binding.nextFire = schedule.next(Instant.now());
            bindings.save(binding);
        }
    }

    @Scheduled(fixedDelay = 1000)
    public void tick() {
        Instant now = Instant.now();
        for (Workflow workflow : engine.workflows.findByEnabledTrueAndNextFireLessThanEqual(now)) {
            try { fireCron(workflow); } catch (ConcurrencyFailureException e) { log.debug("Cron slot taken by another instance", e); }
            catch (RuntimeException e) { log.warn("Cron of workflow {} failed", workflow.id, e); }
        }
        for (ScheduleBinding binding : bindings.findDue(now)) {
            try { fireBinding(binding.id, now); } catch (ConcurrencyFailureException e) { log.debug("Schedule slot taken by another instance", e); }
            catch (RuntimeException e) { log.warn("Schedule binding {} failed", binding.id, e); }
        }
    }

    private void fireCron(Workflow workflow) {
        Instant slot = workflow.nextFire;
        if (!engine.executions.existsByWorkflowIdAndScheduledFor(workflow.id, slot))
            engine.enqueueOccurrence(workflow.id, Map.of("scheduledAt", slot.toString()), "CRON", null, slot, Engine.cronKey(workflow.id, slot));
        transactions.executeWithoutResult(status -> engine.workflows.findById(workflow.id).ifPresent(fresh -> {
            if (!slot.equals(fresh.nextFire)) return;
            fresh.nextFire = Engine.next(engine.definitions.parse(fresh.yaml).cron(), slot);
            engine.workflows.save(fresh);
        }));
    }

    private void fireBinding(String bindingId, Instant now) {
        ScheduleBinding binding = bindings.findById(bindingId).orElse(null);
        if (binding == null) return;
        Workflow workflow = engine.workflows.findById(binding.workflowId).orElse(null);
        ScheduleDefinition schedule = definitions.findById(binding.scheduleId).orElse(null);
        if (workflow == null || schedule == null) { bindings.delete(binding); return; }
        if (binding.scheduleVersion != schedule.version) {
            binding.scheduleVersion = schedule.version;
            binding.nextFire = schedule.next(now);
            bindings.save(binding);
            return;
        }
        if (!workflow.enabled || !schedule.enabled || binding.nextFire == null || binding.nextFire.isAfter(now)) return;
        Instant slot = binding.nextFire;
        engine.enqueueOccurrence(workflow.id, Map.of("scheduledAt", slot.toString(), "scheduleId", schedule.id), "SCHEDULE",
                schedule.id, slot, workflow.id + "|" + schedule.id + "|" + slot);
        binding.nextFire = schedule.next(slot);
        bindings.save(binding);
    }

    @EventListener(ApplicationReadyEvent.class)
    @org.springframework.core.annotation.Order(1)
    public void startup() {
        for (Workflow workflow : engine.workflows.findAll()) {
            try {
                transactions.executeWithoutResult(status -> sync(workflow));
            } catch (RuntimeException e) {
                log.warn("Schedules of workflow {} could not be synchronized: {}", workflow.id, e.getMessage());
                continue;
            }
            for (ScheduleBinding binding : bindings.findByWorkflowId(workflow.id)) {
                ScheduleDefinition schedule = definitions.findById(binding.scheduleId).orElseThrow();
                if (workflow.enabled && schedule.enabled && schedule.kind.equals("STARTUP") && schedule.activeOn(LocalDate.now(ZoneId.of(schedule.zoneId))))
                    engine.enqueueOccurrence(workflow.id, Map.of("scheduleId", schedule.id), "STARTUP", schedule.id, null, null);
            }
        }
    }
}

@RestController
@RequestMapping("/api/schedules")
class ScheduleApi {
    private final Schedules schedules;
    private final Access access;

    ScheduleApi(Schedules schedules, Access access) { this.schedules = schedules; this.access = access; }

    /**
     * The shared catalogue, for super administrators, who manage it, and for those who can edit a workflow, who
     * pick its schedules there. The others get the schedules of the workflows they can read.
     */
    @GetMapping
    public List<ScheduleDefinition> list() {
        AppUser user = access.user();
        List<ScheduleDefinition> all = schedules.definitions.findAll(org.springframework.data.domain.Sort.by("id"));
        if (Access.canWriteSomewhere(user)) return all;
        Set<String> visible = new HashSet<>();
        for (ScheduleBinding binding : schedules.bindings.findAll())
            if (Access.allows(user, binding.workflowId, false, Role.READER)) visible.add(binding.scheduleId);
        return all.stream().filter(schedule -> visible.contains(schedule.id)).toList();
    }

    /** Derives a missing id from the name, then checks the definition. */
    private static void check(ScheduleDefinition request) {
        if (request.id == null || request.id.isBlank()) request.id = io.hulotask.protocol.Slugs.of(request.name);
        request.validate();
    }

    @GetMapping("/bindings/{workflowId}")
    public List<ScheduleBinding> bindings(@PathVariable String workflowId) {
        access.require(workflowId, false, Role.READER);
        return schedules.bindings.findByWorkflowId(workflowId);
    }

    @PostMapping
    public ScheduleDefinition save(@RequestBody ScheduleDefinition request) {
        access.requireAdmin();
        check(request);
        return schedules.transactions.execute(status -> {
            ScheduleDefinition old = schedules.definitions.findById(request.id).orElse(null);
            request.version = old == null ? 0 : old.version;
            request.updatedAt = Instant.now();
            return schedules.definitions.save(request);
        });
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        access.requireAdmin();
        schedules.transactions.executeWithoutResult(status -> {
            if (!schedules.bindings.findByScheduleId(id).isEmpty())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Retirez cette planification des workflows avant de la supprimer");
            schedules.definitions.deleteById(id);
        });
    }

    @PostMapping("/preview")
    public List<Instant> preview(@RequestBody ScheduleDefinition request) {
        access.user();
        check(request);
        List<Instant> result = new ArrayList<>();
        Instant cursor = Instant.now();
        for (int i = 0; i < 5; i++) {
            cursor = request.next(cursor);
            if (cursor == null) break;
            result.add(cursor);
        }
        return result;
    }
}
