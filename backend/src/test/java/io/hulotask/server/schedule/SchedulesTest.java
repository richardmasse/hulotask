package io.hulotask.server.schedule;
import io.hulotask.server.engine.Engine;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.workflow.Workflow;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:schedules;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000","hulotask.workers=2"}) @AutoConfigureMockMvc
class SchedulesTest {
 @Autowired Schedules schedules;@Autowired Engine engine;@Autowired MockMvc mvc;@Autowired com.fasterxml.jackson.databind.ObjectMapper json;
 @Test void namedSchedulesAreSnapshottedAndDueSlotsAreNotDuplicated(){
    var s=new ScheduleDefinition();s.id="once-"+UUID.randomUUID();s.name="Once";s.kind="ONCE";s.zoneId="UTC";s.startDate=LocalDate.now(ZoneOffset.UTC).plusDays(1);s.atTime=LocalTime.NOON;s=schedules.definitions.save(s);
    Workflow w=engine.save("id: scheduled-"+UUID.randomUUID()+"\nscheduleIds: ["+s.id+"]\ntasks:\n  - id: hello\n    type: shell\n    command: echo hello\n");schedules.sync(w);
    var b=schedules.bindings.findByWorkflowId(w.id).getFirst();Instant slot=Instant.now().minusSeconds(1);b.nextFire=slot;schedules.bindings.save(b);
    schedules.tick();schedules.tick();assertThat(engine.executions.findAll().stream().filter(e->w.id.equals(e.workflowId))).hasSize(1);
    var run=engine.executions.findAll().stream().filter(e->w.id.equals(e.workflowId)).findFirst().orElseThrow();assertThat(run.scheduleId).isEqualTo(s.id);assertThat(run.definition).contains("scheduleIds");
    schedules.bindings.deleteAll(schedules.bindings.findByWorkflowId(w.id));engine.workflows.deleteById(w.id);
 }
 @Test void timelineReturnsMoreThanOneHundredAndUsesStablePages() throws Exception {
    String workflow="history-"+UUID.randomUUID();Instant now=Instant.now();List<Execution> runs=new ArrayList<>();for(int i=0;i<125;i++){Execution run=new Execution();run.workflowId=workflow;run.createdAt=now.minusSeconds(i+1);run.status=ExecutionStatus.SUCCESS;run.definition="";run.parameters="{}";runs.add(run);}engine.executions.saveAll(runs);
    var first=mvc.perform(get("/api/executions/timeline").header("X-API-Key","local-development-key").param("from",now.minusSeconds(300).toString()).param("to",now.toString()).param("size","100")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertThat(json.readTree(first).get("items").size()).isEqualTo(100);assertThat(json.readTree(first).get("hasNext").asBoolean()).isTrue();
    var second=mvc.perform(get("/api/executions/timeline").header("X-API-Key","local-development-key").param("from",now.minusSeconds(300).toString()).param("to",now.toString()).param("size","100").param("page","1")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();assertThat(json.readTree(second).get("items").size()).isGreaterThanOrEqualTo(25);engine.executions.deleteAll(runs);
 }
 @Test void apiRejectsMissingScheduleWithoutSavingWorkflow() throws Exception {
    String id="missing-"+UUID.randomUUID();mvc.perform(post("/api/workflows").header("X-API-Key","local-development-key").contentType("application/json").content(json.writeValueAsString(Map.of("yaml","id: "+id+"\nscheduleIds: [not-existing]\ntasks:\n  - id: hello\n    type: shell\n    command: echo hello\n")))).andExpect(status().isBadRequest());assertThat(engine.workflows.existsById(id)).isFalse();
 }
 @Test void startupRespectsWorkflowPauseAndDuration(){
    var s=new ScheduleDefinition();s.id="boot-"+UUID.randomUUID();s.name="On startup";s.kind="STARTUP";s.startDate=LocalDate.now();s=schedules.definitions.save(s);
    Workflow w=engine.save("id: startup-"+UUID.randomUUID()+"\nscheduleIds: ["+s.id+"]\ntasks:\n  - id: hello\n    type: shell\n    command: echo hello\n");w.enabled=false;engine.workflows.save(w);String pausedId=w.id;schedules.startup();assertThat(engine.executions.findAll().stream().filter(e->pausedId.equals(e.workflowId))).isEmpty();
    w=engine.workflows.findById(w.id).orElseThrow();w.enabled=true;engine.workflows.save(w);String workflowId=w.id;schedules.startup();assertThat(engine.executions.findAll().stream().filter(e->workflowId.equals(e.workflowId))).hasSize(1);
    s.endDate=LocalDate.now().minusDays(1);schedules.definitions.save(s);schedules.startup();assertThat(engine.executions.findAll().stream().filter(e->workflowId.equals(e.workflowId))).hasSize(1);
    schedules.bindings.deleteAll(schedules.bindings.findByWorkflowId(w.id));engine.workflows.deleteById(w.id);
 }
}

