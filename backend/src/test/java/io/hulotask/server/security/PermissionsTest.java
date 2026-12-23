package io.hulotask.server.security;
import io.hulotask.server.engine.Engine;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.workflow.Workflow;
import jakarta.servlet.http.Cookie;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import java.util.*;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:permissions;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"})@AutoConfigureMockMvc
class PermissionsTest {
 @Autowired MockMvc mvc;@Autowired Users users;@Autowired Engine engine;@Autowired ObjectMapper json;
 private String id(){return "perm-"+UUID.randomUUID();}
 private String workflow(){return engine.save("id: "+id()+"\ntasks:\n  - id: run\n    type: shell\n    command: echo permissions\n").id;}
 private Cookie account(Role role,Map<String,ResourceGrant> grants)throws Exception{String name=id();users.save(new Users.UserRequest(name,name,"test-password-long",role,true,grants),false);return login(name);}
 private Cookie login(String name)throws Exception{var response=mvc.perform(post("/api/auth/login").header("X-Requested-With","hulotask-console").contentType("application/json").content(json.writeValueAsString(Map.of("username",name,"password","test-password-long")))).andExpect(status().isOk()).andExpect(jsonPath("$.passwordHash").doesNotExist()).andReturn().getResponse();String header=response.getHeader("Set-Cookie");assertThat(header).contains("HttpOnly","SameSite=Strict");return new Cookie("HULOTASK_SESSION",header.substring("HULOTASK_SESSION=".length()).split(";",2)[0]);}
 private MockHttpServletRequestBuilder session(MockHttpServletRequestBuilder request,Cookie cookie){return request.cookie(cookie).header("X-Requested-With","hulotask-console");}
 @Test void readerCannotExecuteEditOrListUsers()throws Exception{
  String flow=workflow();Cookie reader=account(Role.READER,Map.of(flow,new ResourceGrant(Role.READER,Role.READER)));
  mvc.perform(session(get("/api/workflows/"+flow),reader)).andExpect(status().isOk());
  mvc.perform(session(post("/api/workflows/"+flow+"/executions"),reader)).andExpect(status().isForbidden());
  mvc.perform(session(post("/api/triggers/"+flow),reader)).andExpect(status().isForbidden());
  mvc.perform(session(patch("/api/workflows/"+flow).contentType("application/json").content("{\"enabled\":false}"),reader)).andExpect(status().isForbidden());
  mvc.perform(session(delete("/api/workflows/"+flow),reader)).andExpect(status().isForbidden());
  mvc.perform(session(get("/api/users"),reader)).andExpect(status().isForbidden());
 }
 @Test void runnerCanLaunchReplayAndCancelButCannotEdit()throws Exception{
  String flow=workflow();Cookie runner=account(Role.RUN,Map.of(flow,new ResourceGrant(Role.READER,Role.RUN)));
  var response=mvc.perform(session(post("/api/workflows/"+flow+"/executions"),runner)).andExpect(status().isAccepted()).andReturn().getResponse();String run=json.readTree(response.getContentAsString()).get("id").asText();
  mvc.perform(session(post("/api/executions/"+run+"/cancel"),runner)).andExpect(status().isOk());
  mvc.perform(session(post("/api/executions/"+run+"/replay"),runner)).andExpect(status().isAccepted());
  mvc.perform(session(put("/api/workflows/"+flow).contentType("application/json").content(json.writeValueAsString(Map.of("yaml",engine.workflows.findById(flow).orElseThrow().yaml))),runner)).andExpect(status().isForbidden());
 }
 @Test void independentScopesProtectListsDetailsAndLogs()throws Exception{
  String allowed=workflow(),hidden=workflow();Execution run=engine.start(hidden,Map.of(),"TEST");Cookie reader=account(Role.READER,Map.of(allowed,new ResourceGrant(Role.READER,Role.NONE),hidden,new ResourceGrant(Role.NONE,Role.NONE)));
  mvc.perform(session(get("/api/workflows"),reader)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(allowed));
  mvc.perform(session(get("/api/workflows/"+hidden),reader)).andExpect(status().isForbidden());
  mvc.perform(session(get("/api/executions/"+run.id),reader)).andExpect(status().isForbidden());
  mvc.perform(session(get("/api/executions/"+run.id+"/tasks"),reader)).andExpect(status().isForbidden());
  mvc.perform(session(get("/api/executions"),reader)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
  mvc.perform(session(get("/api/executions/timeline").param("from",Instant.now().minusSeconds(3600).toString()).param("to",Instant.now().plusSeconds(1).toString()),reader)).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
  mvc.perform(session(get("/api/schedules"),reader)).andExpect(status().isOk());
  mvc.perform(session(post("/api/schedules").contentType("application/json").content("{}"),reader)).andExpect(status().isForbidden());
 }
 @Test void timelineWildcardStillHonorsExplicitDenials()throws Exception{
  String hidden=workflow();engine.start(hidden,Map.of(),"TEST");Cookie reader=account(Role.READER,Map.of("*",new ResourceGrant(Role.READER,Role.READER),hidden,new ResourceGrant(Role.NONE,Role.NONE)));
  var response=mvc.perform(session(get("/api/executions/timeline").param("from",Instant.now().minusSeconds(3600).toString()).param("to",Instant.now().plusSeconds(1).toString()).param("size","1000"),reader)).andExpect(status().isOk()).andReturn().getResponse();
  for(var item:json.readTree(response.getContentAsString()).get("items"))assertThat(item.get("workflowId").asText()).isNotEqualTo(hidden);
 }
 @Test void explicitDenialOverridesWildcard()throws Exception{String flow=workflow();Cookie reader=account(Role.RUN,Map.of("*",new ResourceGrant(Role.READER,Role.RUN),flow,new ResourceGrant(Role.NONE,Role.NONE)));mvc.perform(session(get("/api/workflows/"+flow),reader)).andExpect(status().isForbidden());mvc.perform(session(post("/api/workflows/"+flow+"/executions"),reader)).andExpect(status().isForbidden());}
 private String body(String yaml)throws Exception{return json.writeValueAsString(Map.of("yaml",yaml));}
 private String source(String flow){return engine.workflows.findById(flow).orElseThrow().yaml;}
 @Test void writerEditsAndRunsButCannotCreateDisableOrDelete()throws Exception{
  String flow=workflow(),other=workflow(),created=id();Cookie writer=account(Role.READER,Map.of(flow,new ResourceGrant(Role.WRITER,Role.NONE)));
  mvc.perform(session(post("/api/workflows").contentType("application/json").content(body(source(flow))),writer)).andExpect(status().isOk());
  mvc.perform(session(put("/api/workflows/"+flow).contentType("application/json").content(body(source(flow))),writer)).andExpect(status().isOk());
  mvc.perform(session(put("/api/workflows/"+flow+"/layout").contentType("application/json").content("{\"layout\":\"{}\"}"),writer)).andExpect(status().isOk());
  mvc.perform(session(post("/api/workflows/"+flow+"/executions"),writer)).andExpect(status().isAccepted());
  mvc.perform(session(patch("/api/workflows/"+flow).contentType("application/json").content("{\"enabled\":false}"),writer)).andExpect(status().isForbidden());
  mvc.perform(session(delete("/api/workflows/"+flow),writer)).andExpect(status().isForbidden());
  mvc.perform(session(put("/api/workflows/"+other).contentType("application/json").content(body(source(other))),writer)).andExpect(status().isForbidden());
  Cookie everywhere=account(Role.READER,Map.of("*",new ResourceGrant(Role.WRITER,Role.NONE)));String yaml="id: "+created+"\ntasks:\n  - id: run\n    type: shell\n    command: echo x\n";
  mvc.perform(session(post("/api/workflows").contentType("application/json").content(body(yaml)),everywhere)).andExpect(status().isForbidden());
  mvc.perform(session(put("/api/workflows/"+created).contentType("application/json").content(body(yaml)),everywhere)).andExpect(status().isForbidden());
  assertThat(engine.workflows.existsById(created)).isFalse();
 }
 @Test void namespaceAdministratorManagesItsWorkflowsButNotThePlatform()throws Exception{
  String created=id();Cookie admin=account(Role.READER,Map.of("default.*",new ResourceGrant(Role.ADMIN,Role.NONE)));
  mvc.perform(session(post("/api/workflows").contentType("application/json").content(body("id: "+created+"\ntasks:\n  - id: run\n    type: shell\n    command: echo x\n")),admin)).andExpect(status().isOk());
  mvc.perform(session(patch("/api/workflows/"+created).contentType("application/json").content("{\"enabled\":false}"),admin)).andExpect(status().isOk());
  mvc.perform(session(delete("/api/workflows/"+created),admin)).andExpect(status().isNoContent());
  for(String path:List.of("/api/users","/api/agent-tokens","/api/installed-plugins"))mvc.perform(session(get(path),admin)).andExpect(status().isForbidden());
  mvc.perform(session(post("/api/namespaces").contentType("application/json").content("{\"id\":\"mine\"}"),admin)).andExpect(status().isForbidden());
 }
 @Test void rolesAreCheckedAndCompleted(){
  java.util.function.BiFunction<Role,ResourceGrant,AppUser> save=(role,grant)->{String name=id();return users.save(new Users.UserRequest(name,name,"test-password-long",role,true,grant==null?null:Map.of("report",grant)),false);};
  assertThatThrownBy(()->save.apply(Role.READER,new ResourceGrant(Role.ADMIN,Role.RUN))).hasMessageContaining("whole namespace");
  assertThatThrownBy(()->save.apply(Role.READER,new ResourceGrant(Role.RUN,Role.RUN))).hasMessageContaining("Workflow role");
  assertThatThrownBy(()->save.apply(Role.READER,new ResourceGrant(Role.READER,Role.ADMIN))).hasMessageContaining("Execution role");
  assertThatThrownBy(()->save.apply(Role.ADMIN,null)).hasMessageContaining("SUPER_ADMIN");
  assertThat(save.apply(Role.READER,new ResourceGrant(Role.WRITER,Role.NONE)).grants.get("report").executionRole).isEqualTo(Role.RUN);
  assertThat(save.apply(Role.RUN,null).grants.get("*")).satisfies(g->{assertThat(g.workflowRole).isEqualTo(Role.READER);assertThat(g.executionRole).isEqualTo(Role.RUN);});
  AppUser second=save.apply(Role.SUPER_ADMIN,null);assertThat(second.grants).isEmpty();users.repository.deleteById(second.username);
 }
 @Test void logoutCsrfAndRevocation()throws Exception{
  String name=id();var request=new Users.UserRequest(name,name,"test-password-long",Role.READER,true,Map.of());users.save(request,false);Cookie cookie=login(name);
  mvc.perform(post("/api/auth/logout").cookie(cookie)).andExpect(status().isForbidden());
  mvc.perform(session(post("/api/auth/logout"),cookie)).andExpect(status().isNoContent());mvc.perform(session(get("/api/auth/me"),cookie)).andExpect(status().isUnauthorized());
  cookie=login(name);users.save(new Users.UserRequest(name,name,"",Role.READER,false,Map.of()),true);mvc.perform(session(get("/api/auth/me"),cookie)).andExpect(status().isUnauthorized());
 }
 @Test void sessionStoresOnlyHashedTokenAndPassword(){AppUser admin=users.repository.findById("admin").orElseThrow();assertThat(admin.passwordHash).doesNotContain("local-development-key");}
 @Test void lastAdministratorCannotBeDisabled(){assertThatThrownBy(()->users.save(new Users.UserRequest("admin","Administrator","",Role.SUPER_ADMIN,false,Map.of()),true)).hasMessageContaining("at least one");}
 @Test void subflowsCannotBypassExecutionScope()throws Exception{String child=workflow();Workflow parent=engine.save("id: "+id()+"\ntasks:\n  - id: child\n    type: subflow\n    workflow: "+child+"\n");Cookie runner=account(Role.RUN,Map.of(parent.id,new ResourceGrant(Role.READER,Role.RUN)));mvc.perform(session(post("/api/workflows/"+parent.id+"/executions"),runner)).andExpect(status().isForbidden());}
 @Test void snapshotsSurviveWorkflowEdits(){
  String source="id: "+id()+"\ntasks:\n  - id: first\n    type: shell\n    command: echo original\n";Workflow flow=engine.save(source);
  Execution run=engine.start(flow.id,Map.of(),"TEST");engine.save(source.replace("echo original","exit 9"));
  await().atMost(Duration.ofSeconds(15)).until(()->engine.get(run.id).status==ExecutionStatus.SUCCESS);
  Execution replay=engine.replay(run.id);await().atMost(Duration.ofSeconds(15)).until(()->engine.get(replay.id).status==ExecutionStatus.SUCCESS);assertThat(engine.get(replay.id).definition).doesNotContain("exit 9");
 }
 @Test void libraryReferencesAreRejected(){assertThatThrownBy(()->engine.definitions.parse("id: bad\ntasks:\n  - id: x\n    taskRef: hello\n")).hasMessageContaining("no longer exists");}
}
