package io.hulotask.server.security;

import jakarta.persistence.*;
import java.util.Set;

@Embeddable
public class ResourceGrant {
    private static final Set<Role> WORKFLOW_ROLES = Set.of(Role.NONE, Role.READER, Role.WRITER, Role.ADMIN);
    private static final Set<Role> EXECUTION_ROLES = Set.of(Role.NONE, Role.READER, Role.RUN);

    @Enumerated(EnumType.STRING) public Role workflowRole = Role.NONE;
    @Enumerated(EnumType.STRING) public Role executionRole = Role.NONE;

    public ResourceGrant() {}
    public ResourceGrant(Role workflow, Role execution) { workflowRole = workflow; executionRole = execution; }

    /** What a role alone gives on a scope, when an account is created without grants. */
    static ResourceGrant of(Role role) {
        return new ResourceGrant(role == Role.RUN ? Role.READER : role, role == Role.READER ? Role.READER : Role.RUN);
    }

    /** The grant to store for {@code scope}: whoever edits or administers a workflow also runs it. */
    ResourceGrant checked(String scope) {
        if (workflowRole == null || !WORKFLOW_ROLES.contains(workflowRole))
            throw new IllegalArgumentException("Workflow role of " + scope + ": choose NONE, READER, WRITER or ADMIN");
        if (workflowRole == Role.ADMIN && !scope.equals("*") && !scope.endsWith(".*"))
            throw new IllegalArgumentException("ADMIN is granted on a whole namespace; choose WRITER on the workflow " + scope);
        Role execution = workflowRole.permits(Role.WRITER) ? Role.RUN : executionRole;
        if (execution == null || !EXECUTION_ROLES.contains(execution))
            throw new IllegalArgumentException("Execution role of " + scope + ": choose NONE, READER or RUN");
        return new ResourceGrant(workflowRole, execution);
    }
}
