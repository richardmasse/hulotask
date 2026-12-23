package io.hulotask.job;

import java.lang.annotation.*;

/**
 * Publishes a Spring bean method as a job that Hulotask workflows can run ({@code type: job}).
 *
 * <pre>{@code
 * @HulotaskJob(namespace = "finance", id = "close-month", name = "Monthly closing", timeoutSeconds = 1800, retries = 2)
 * public CloseReport closeMonth(@HulotaskParam("month") YearMonth month, JobContext ctx) { ... }
 * }</pre>
 *
 * Parameters are bound by name from the task's {@code params} and converted with Jackson; a
 * {@link JobContext} parameter gives access to logs, progress and cancellation. The return value
 * becomes the task output (JSON for objects).
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface HulotaskJob {
    /**
     * Namespace of the job. It must exist in the orchestrator. Jobs of the default namespace are shared:
     * every namespace can use them.
     */
    String namespace() default "";
    /**
     * Identifier of the job, unique in its namespace (letters, digits, dots, underscores, hyphens); this is
     * what workflows reference. By default it is derived from {@link #name()}
     * ("Monthly closing" gives {@code monthly-closing}; a name that is already a valid identifier is kept as is),
     * then from the method name.
     */
    String id() default "";
    /** Name displayed in the console, free text. */
    String name() default "";
    String description() default "";
    /** Default timeout of one attempt, overridable per task. */
    int timeoutSeconds() default 300;
    /** Default number of retries after a failure, overridable per task. */
    int retries() default 0;
    int retryDelaySeconds() default 1;
    /** Maximum attempts of this job running at once across all instances; 0 means unlimited. */
    int concurrency() default 0;
}
