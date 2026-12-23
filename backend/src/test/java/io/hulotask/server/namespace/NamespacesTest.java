package io.hulotask.server.namespace;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.server.TestSupport;
import io.hulotask.server.engine.Engine;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.security.Access;
import io.hulotask.server.security.AppUser;
import io.hulotask.server.security.ResourceGrant;
import io.hulotask.server.security.Role;
import io.hulotask.server.security.Users;
import io.hulotask.server.workflow.Workflow;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:namespaces;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"})
@AutoConfigureMockMvc
class NamespacesTest {
    @Autowired MockMvc mvc;
    @Autowired Users users;
    @Autowired Engine engine;
    @Autowired ObjectMapper json;

    private static String unique(String prefix) { return prefix + UUID.randomUUID().toString().substring(0, 8); }

    private String namespace() throws Exception {
        String id = unique("ns-");
        mvc.perform(admin(post("/api/namespaces")).contentType("application/json").content(json.writeValueAsString(Map.of("id", id, "description", "Test"))))
                .andExpect(status().isCreated());
        return id;
    }

    private MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder request) { return request.header("X-API-Key", "local-development-key"); }
    private MockHttpServletRequestBuilder session(MockHttpServletRequestBuilder request, Cookie cookie) { return request.cookie(cookie).header("X-Requested-With", "hulotask-console"); }

    private Cookie account(Map<String, ResourceGrant> grants) throws Exception {
        String name = unique("user-");
        users.save(new Users.UserRequest(name, name, "test-password-long", Role.READER, true, grants), false);
        var response = mvc.perform(post("/api/auth/login").header("X-Requested-With", "hulotask-console").contentType("application/json")
                .content(json.writeValueAsString(Map.of("username", name, "password", "test-password-long")))).andExpect(status().isOk()).andReturn().getResponse();
        return new Cookie("HULOTASK_SESSION", response.getHeader("Set-Cookie").substring("HULOTASK_SESSION=".length()).split(";", 2)[0]);
    }

    private static String flow(String namespace, String id, String command) {
        return "id: " + id + "\nnamespace: " + namespace + "\ntasks:\n  - id: run\n    type: shell\n    command: echo " + command + "\n";
    }

    @Test
    void sameIdLivesInSeveralNamespacesAndReferencesResolveLocally() throws Exception {
        String a = namespace(), b = namespace(), id = unique("flow-");
        engine.save(flow(a, "child", "child-" + a));
        engine.save(flow(b, "child", "child-" + b));
        String parent = "tasks:\n  - id: sub\n    type: subflow\n    workflow: child\n";
        Workflow inA = engine.save("id: " + id + "\nnamespace: " + a + "\n" + parent);
        Workflow inB = engine.save("id: " + id + "\nnamespace: " + b + "\n" + parent);

        assertThat(inA.id).isEqualTo(a + "." + id);
        assertThat(inA.namespace).isEqualTo(a);
        assertThat(inB.id).isEqualTo(b + "." + id);

        Execution run = TestSupport.finished(engine, engine.start(inB.id, Map.of(), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(run.namespace).isEqualTo(b);
        Execution child = engine.get(TestSupport.task(engine, run, "sub").childExecutionId());
        assertThat(child.workflowId).isEqualTo(b + ".child");
        await().atMost(Duration.ofSeconds(15)).until(() -> engine.get(child.id).status == ExecutionStatus.SUCCESS);
    }

    @Test
    void defaultNamespaceKeepsUnprefixedKeysAndQualifiedReferencesReachOtherNamespaces() throws Exception {
        String shared = namespace(), id = unique("flow-");
        engine.save(flow(shared, "common", "shared"));
        Workflow flow = engine.save("id: " + id + "\ntasks:\n  - id: x\n    type: subflow\n    workflow: " + shared + ".common\n");
        assertThat(flow.id).isEqualTo(id);
        assertThat(flow.namespace).isEqualTo(Namespaces.DEFAULT);
        Execution run = TestSupport.finished(engine, engine.start(flow.id, Map.of(), "TEST"));
        assertThat(engine.get(TestSupport.task(engine, run, "x").childExecutionId()).workflowId).isEqualTo(shared + ".common");
    }

    @Test
    void unknownNamespacesAndInvalidNamesAreRejected() throws Exception {
        assertThatThrownBy(() -> engine.definitions.parse(flow("does-not-exist", "x", "hi"))).hasMessageContaining("Namespace inconnu");
        mvc.perform(admin(post("/api/namespaces")).contentType("application/json").content("{\"id\":\"Bad Name\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void namespaceGrantScopesWorkflowsAndExecutions() throws Exception {
        String mine = namespace(), other = namespace();
        Workflow visible = engine.save(flow(mine, "job", "mine"));
        Workflow hidden = engine.save(flow(other, "job", "other"));
        engine.start(visible.id, Map.of(), "TEST");
        engine.start(hidden.id, Map.of(), "TEST");
        Cookie reader = account(Map.of(mine + ".*", new ResourceGrant(Role.READER, Role.READER)));

        mvc.perform(session(get("/api/workflows"), reader)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(visible.id));
        mvc.perform(session(get("/api/workflows/" + hidden.id), reader)).andExpect(status().isForbidden());
        var executions = json.readTree(mvc.perform(session(get("/api/executions"), reader)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(executions).isNotEmpty().allMatch(e -> e.get("namespace").asText().equals(mine));
        mvc.perform(session(get("/api/executions/timeline").param("from", Instant.now().minusSeconds(3600).toString())
                .param("to", Instant.now().plusSeconds(5).toString()).param("namespace", other), reader))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(session(get("/api/namespaces"), reader)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.contains(mine)));
    }

    @Test
    void explicitWorkflowGrantOverridesNamespaceGrant() throws Exception {
        String ns = namespace();
        Workflow open = engine.save(flow(ns, "open", "a")), closed = engine.save(flow(ns, "closed", "b"));
        engine.start(closed.id, Map.of(), "TEST");
        Cookie reader = account(Map.of(ns + ".*", new ResourceGrant(Role.READER, Role.READER), closed.id, new ResourceGrant(Role.NONE, Role.NONE)));
        mvc.perform(session(get("/api/workflows/" + open.id), reader)).andExpect(status().isOk());
        mvc.perform(session(get("/api/workflows/" + closed.id), reader)).andExpect(status().isForbidden());
        var executions = json.readTree(mvc.perform(session(get("/api/executions").param("namespace", ns), reader)).andReturn().getResponse().getContentAsString());
        assertThat(executions).noneMatch(e -> e.get("workflowId").asText().equals(closed.id));
    }

    @Test
    void onlySuperAdministratorsManageTheSharedSchedules() throws Exception {
        String ns = namespace(), id = unique("nightly-"), unused = unique("unused-");
        Cookie owner = account(Map.of(ns + ".*", new ResourceGrant(Role.ADMIN, Role.RUN)));
        Cookie reader = account(Map.of(ns + ".*", new ResourceGrant(Role.READER, Role.NONE)));
        String schedule = "{\"id\":\"" + id + "\",\"name\":\"Nightly\",\"kind\":\"CRON\",\"cron\":\"0 0 2 * * *\",\"zoneId\":\"UTC\"}";
        mvc.perform(session(post("/api/schedules"), owner).contentType("application/json").content(schedule)).andExpect(status().isForbidden());
        for (String content : List.of(schedule, schedule.replace(id, unused)))
            mvc.perform(admin(post("/api/schedules")).contentType("application/json").content(content)).andExpect(status().isOk());
        mvc.perform(admin(post("/api/schedules")).contentType("application/json").content(schedule.replace("\"kind\"", "\"namespace\":\"" + ns + "\",\"kind\"")))
                .andExpect(status().isBadRequest());
        mvc.perform(session(delete("/api/schedules/" + unused), owner)).andExpect(status().isForbidden());
        // Any workflow binds the schedule by its id, whatever its namespace.
        mvc.perform(session(post("/api/workflows"), owner).contentType("application/json")
                .content(json.writeValueAsString(Map.of("yaml", "id: nightly-run\nnamespace: " + ns + "\nscheduleIds: [" + id + "]\ntasks:\n  - id: x\n    type: shell\n    command: echo ok\n"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(ns + ".nightly-run"));
        mvc.perform(session(get("/api/schedules/bindings/" + ns + ".nightly-run"), owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].scheduleId").value(id));
        // Editors pick from the whole catalogue; readers see the schedules of their workflows.
        mvc.perform(session(get("/api/schedules"), owner)).andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.hasItems(id, unused)));
        mvc.perform(session(get("/api/schedules"), reader)).andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.contains(id)));
        mvc.perform(session(get("/api/schedules"), account(Map.of()))).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void onlyEmptyNonDefaultNamespacesCanBeDeleted() throws Exception {
        String used = namespace(), empty = namespace();
        engine.save(flow(used, "x", "y"));
        mvc.perform(admin(delete("/api/namespaces/" + used))).andExpect(status().isConflict());
        mvc.perform(admin(delete("/api/namespaces/" + Namespaces.DEFAULT))).andExpect(status().isBadRequest());
        mvc.perform(admin(delete("/api/namespaces/" + empty))).andExpect(status().isNoContent());
    }

    @Test
    void keysAndReferences() {
        assertThat(Namespaces.key("default", "a")).isEqualTo("a");
        assertThat(Namespaces.key("fin", "a")).isEqualTo("fin.a");
        assertThat(Namespaces.qualify("a", "fin")).isEqualTo("fin.a");
        assertThat(Namespaces.qualify("default.a", "fin")).isEqualTo("a");
        assertThat(Namespaces.qualify("ops.a", "fin")).isEqualTo("ops.a");
        assertThat(Namespaces.of("fin.a")).isEqualTo("fin");
        assertThat(Namespaces.of("a")).isEqualTo("default");
        assertThat(Namespaces.local("fin.a")).isEqualTo("a");
    }

    @Test
    void namespaceScopeMustNameAnExistingNamespace() throws Exception {
        String ns = namespace(), name = unique("scope-");
        assertThatThrownBy(() -> users.save(new Users.UserRequest(name, name, "test-password-long", Role.READER, true,
                Map.of(unique("missing-") + ".*", new ResourceGrant(Role.READER, Role.READER))), false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown namespace");
        AppUser saved = users.save(new Users.UserRequest(name, name, "test-password-long", Role.READER, true,
                Map.of("*", new ResourceGrant(Role.READER, Role.NONE), ns + ".*", new ResourceGrant(Role.ADMIN, Role.RUN))), false);
        assertThat(saved.grants).containsKeys("*", ns + ".*");
        assertThat(Access.canAdminNamespace(saved, ns)).isTrue();
        assertThat(Access.canAdminNamespace(saved, Namespaces.DEFAULT)).isFalse();
        saved.grants.put("*", new ResourceGrant(Role.ADMIN, Role.RUN));
        assertThat(Access.canAdminNamespace(saved, Namespaces.DEFAULT)).isTrue();
    }
}
