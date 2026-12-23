package io.hulotask.server.security;

/**
 * Roles, from the weakest to the strongest: each one includes those before it.
 * <ul>
 * <li>on workflows: NONE, READER, WRITER, or ADMIN on whole namespaces;</li>
 * <li>on executions: NONE, READER, RUN (implied by WRITER and ADMIN on the workflows);</li>
 * <li>on accounts: SUPER_ADMIN may do everything; the other roles are only a default for the grants.</li>
 * </ul>
 */
public enum Role {
    NONE, READER, RUN, WRITER, ADMIN, SUPER_ADMIN;

    public boolean permits(Role required) { return ordinal() >= required.ordinal(); }
}
