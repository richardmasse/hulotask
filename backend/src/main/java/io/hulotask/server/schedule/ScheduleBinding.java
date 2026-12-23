package io.hulotask.server.schedule;
import jakarta.persistence.*;
import java.time.Instant;
@Entity
public class ScheduleBinding {
    @Id public String id;
    public String workflowId, scheduleId;
    public Instant nextFire;
    public long scheduleVersion;
    @Version public long version;
}
