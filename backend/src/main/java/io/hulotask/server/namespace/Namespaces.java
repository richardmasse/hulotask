package io.hulotask.server.namespace;

import io.hulotask.server.agent.AgentRegistry;
import io.hulotask.server.agent.JobDefinition;
import io.hulotask.server.agent.JobDefinitionRepository;
import io.hulotask.server.engine.EventBus;
import io.hulotask.server.security.Access;
import io.hulotask.server.security.AppUser;
import io.hulotask.server.workflow.Definitions;
import io.hulotask.server.workflow.WorkflowRepository;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Namespaces and the naming rules shared by every namespaced resource.
 *
 * <p>A resource is stored under a <em>key</em>: its id in the {@code default} namespace
 * ({@code month-end}), {@code namespace.id} elsewhere ({@code finance.month-end}). Keeping default keys
 * unprefixed means databases, API clients and grants created before namespaces keep working unchanged.
 * References to workflows written in a definition are relative to the namespace of that definition;
 * {@code other.id} points to another namespace. Schedules have no namespace.</p>
 */
@Service
public class Namespaces {
    public static final String DEFAULT = "default";
    public static final String NAME = "[a-z0-9][a-z0-9_-]{0,39}";
    /** A reference: a local id, or {@code namespace.id}. */
    public static final String REF = "(" + NAME + "\\.)?" + Definitions.ID;

    final NamespaceRepository repository;

    public Namespaces(NamespaceRepository repository) { this.repository = repository; }

    // ------------------------------------------------------------------ naming rules

    public static String normalize(String namespace) { return namespace == null || namespace.isBlank() ? DEFAULT : namespace; }

    public static String key(String namespace, String id) {
        namespace = normalize(namespace);
        return DEFAULT.equals(namespace) ? id : namespace + "." + id;
    }

    /** Namespace of a stored key. */
    public static String of(String key) {
        int dot = key == null ? -1 : key.indexOf('.');
        return dot < 0 ? DEFAULT : key.substring(0, dot);
    }

    /** Id of a stored key inside its namespace. */
    public static String local(String key) {
        int dot = key == null ? -1 : key.indexOf('.');
        return dot < 0 ? key : key.substring(dot + 1);
    }

    /** Resolves a reference written in a definition of {@code namespace} to a stored key. */
    public static String qualify(String ref, String namespace) {
        if (ref == null || !ref.matches(REF)) return ref;
        return ref.indexOf('.') < 0 ? key(namespace, ref) : key(of(ref), local(ref));
    }

    public static void validateName(String namespace) {
        if (namespace == null || !namespace.matches(NAME))
            throw new IllegalArgumentException("Namespace : 1 à 40 caractères, minuscules, chiffres, tirets ou soulignés, en commençant par une lettre ou un chiffre");
    }

    // ------------------------------------------------------------------ registry

    public void require(String namespace) {
        validateName(namespace);
        if (!repository.existsById(namespace)) throw new IllegalArgumentException("Namespace inconnu : " + namespace + ". Créez-le d'abord.");
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(0)
    public synchronized void seed() {
        if (repository.existsById(DEFAULT)) return;
        Namespace namespace = new Namespace();
        namespace.id = DEFAULT;
        namespace.description = "Namespace par défaut";
        repository.save(namespace);
    }
}

@RestController
@RequestMapping("/api/namespaces")
class NamespaceApi {
    private final Namespaces namespaces;
    private final Access access;
    private final WorkflowRepository workflows;
    private final EventBus events;
    private final JobDefinitionRepository jobs;
    private final AgentRegistry agents;

    NamespaceApi(Namespaces namespaces, Access access, WorkflowRepository workflows, EventBus events,
                 JobDefinitionRepository jobs, AgentRegistry agents) {
        this.namespaces = namespaces; this.access = access; this.workflows = workflows; this.events = events; this.jobs = jobs; this.agents = agents;
    }

    public record NamespaceRequest(String id, String description) {}

    /** Namespaces in which the user can see at least one resource (all of them for super administrators). */
    @GetMapping
    public List<Namespace> list() {
        AppUser user = access.user();
        return namespaces.repository.findAll(org.springframework.data.domain.Sort.by("id")).stream()
                .filter(n -> Access.canSeeNamespace(user, n.id)).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Namespace create(@RequestBody NamespaceRequest request) {
        access.requireAdmin();
        Namespaces.validateName(request.id());
        if (namespaces.repository.existsById(request.id())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Ce namespace existe déjà");
        Namespace namespace = new Namespace();
        namespace.id = request.id();
        namespace.description = description(request.description());
        namespace.createdAt = Instant.now();
        Namespace saved = namespaces.repository.save(namespace);
        events.publish(EventBus.Event.global("namespace", saved.id));
        return saved;
    }

    @PutMapping("/{id}")
    public Namespace update(@PathVariable String id, @RequestBody NamespaceRequest request) {
        access.requireAdmin();
        Namespace namespace = namespaces.repository.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Namespace inconnu"));
        namespace.description = description(request.description());
        Namespace saved = namespaces.repository.save(namespace);
        events.publish(EventBus.Event.global("namespace", saved.id));
        return saved;
    }

    /** Deletes an empty namespace. Execution history stays readable by super administrators. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        access.requireAdmin();
        if (Namespaces.DEFAULT.equals(id)) throw new IllegalArgumentException("Le namespace par défaut ne peut pas être supprimé");
        if (!namespaces.repository.existsById(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Namespace inconnu");
        if (workflows.existsByNamespace(id))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Supprimez ou déplacez d'abord les workflows de ce namespace");
        List<JobDefinition> published = jobs.findByNamespace(id);
        if (published.stream().anyMatch(job -> agents.online(job.workerGroup)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Une application connectée publie des jobs dans ce namespace");
        jobs.deleteAll(published);
        namespaces.repository.deleteById(id);
        events.publish(EventBus.Event.global("namespace", id));
    }

    private static String description(String value) {
        if (value != null && value.length() > 500) throw new IllegalArgumentException("Description : 500 caractères maximum");
        return value == null || value.isBlank() ? null : value.trim();
    }
}
