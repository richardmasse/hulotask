package io.hulotask.server.security;

import io.hulotask.server.agent.JobDefinition;
import io.hulotask.server.namespace.Namespaces;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Resource permissions. A grant applies to a workflow key ({@code report}, {@code finance.report}), to
 * every workflow of a namespace ({@code finance.*}) or to everything ({@code *}); the most specific grant
 * wins and {@code NONE} denies. Super administrators need no grant.
 */
@Component
public class Access {
    private final HttpServletRequest request;

    public Access(HttpServletRequest request) { this.request = request; }

    public AppUser user() {
        AppUser user = (AppUser) request.getAttribute("hulotask.user");
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in required");
        return user;
    }

    public boolean platformAdmin() { return user().role == Role.SUPER_ADMIN; }
    public void requireAdmin() { if (!platformAdmin()) deny(); }
    public Role role(String id, boolean execution) { return role(user(), id, execution); }
    public boolean allows(String id, boolean execution, Role required) { return role(id, execution).permits(required); }
    public void require(String id, boolean execution, Role required) { if (!allows(id, execution, required)) deny(); }

    /** The jobs of a namespace are readable by anyone who can see something in it. */
    public void requireNamespaceReader(String namespace) { if (!canSeeNamespace(user(), namespace)) deny(); }
    /** The jobs of a namespace are managed by its administrators. */
    public void requireNamespaceAdmin(String namespace) { if (!canAdminNamespace(user(), namespace)) deny(); }

    /** Same rules, outside a request (event streams). */
    public static Role role(AppUser user, String id, boolean execution) {
        if (user.role == Role.SUPER_ADMIN) return Role.SUPER_ADMIN;
        ResourceGrant grant = user.grants.get(id);
        if (grant == null && !"*".equals(id) && !id.endsWith(".*")) grant = user.grants.get(Namespaces.of(id) + ".*");
        if (grant == null) grant = user.grants.get("*");
        return grant == null ? Role.NONE : execution ? grant.executionRole : grant.workflowRole;
    }

    public static boolean allows(AppUser user, String id, boolean execution, Role required) {
        return role(user, id, execution).permits(required);
    }

    /** True if the user may read at least one workflow or execution of the namespace. */
    public static boolean canSeeNamespace(AppUser user, String namespace) {
        if (user.role == Role.SUPER_ADMIN) return true;
        String scope = namespace + ".*";
        if (allows(user, scope, false, Role.READER) || allows(user, scope, true, Role.READER)) return true;
        for (Map.Entry<String, ResourceGrant> grant : user.grants.entrySet()) {
            String key = grant.getKey();
            if (key.equals("*") || key.endsWith(".*") || !Namespaces.of(key).equals(namespace)) continue;
            if (grant.getValue().workflowRole.permits(Role.READER) || grant.getValue().executionRole.permits(Role.READER)) return true;
        }
        return false;
    }

    /** Jobs of the default namespace are shared; the others are visible to those who can see their namespace. */
    public static boolean canSeeJob(AppUser user, JobDefinition job) {
        return Namespaces.DEFAULT.equals(job.namespace) || canSeeNamespace(user, job.namespace);
    }

    /** Administrators of a namespace hold the ADMIN workflow role on {@code namespace.*}, or on {@code *}. */
    public static boolean canAdminNamespace(AppUser user, String namespace) { return allows(user, namespace + ".*", false, Role.ADMIN); }

    /** True if the user may edit at least one workflow, hence choose its schedules. */
    public static boolean canWriteSomewhere(AppUser user) {
        return user.role == Role.SUPER_ADMIN || user.grants.values().stream().anyMatch(grant -> grant.workflowRole.permits(Role.WRITER));
    }

    private void deny() { throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Your role does not allow this action on this resource"); }
}
