**English** | [Français](fr/scheduling-timeline-designer.md)

# Schedules, timeline and graphical designer

The **Workflows** view shows a timeline of the executions of the last 24 hours. The list offers 1 h, 6 h, 12 h, 24 h, 1 day, 7 days and 1 month. "1 day" means a rolling 24 hours; "1 month" keeps the same day of the previous month, capped to that month's last day when needed.

Each workflow has its own row. A green dot means success, yellow a queued or running execution, red a failure or an interruption, grey a cancellation. Close occurrences stack so each stays selectable. Hovering shows the status, date and id; a click opens the details and logs. Filtering respects execution read permissions. The timeline and the list of the Executions view load every page of the period, without the 100-item limit of the home page's recent activity.

## Creating and binding a schedule

Schedules are shared by the whole application, whatever the namespace. Only a SuperAdmin creates, edits, pauses or deletes them, in the **Schedules** menu. Other accounts see there, read-only, those of the workflows they can read, and their next five occurrences. A Writer picks among all existing schedules in their workflow.

Editing a schedule changes the timing of **every** workflow that uses it, in every namespace.

**Upgrading from a version where schedules had a namespace**: `finance.nightly` becomes `nightly`. If another namespace also has a `nightly` schedule, it becomes `finance-nightly`, named "Nightly (finance)"; none is merged or lost, and workflows follow. The server log lists the changes. An API call that still sends a `namespace` other than `default` is refused.

Available modes:

- **Cron**: the classic five fields, or six with seconds first; IANA time zone, for example `Europe/Paris`.
- **Quartz cron**: Quartz syntax, six fields (seconds, minutes, hours, day of month, month, day of week) and an optional year, with `?`, `L`, `W` and `#`. One of the two day fields must be `?`. Days go from 1 (Sunday) to 7 (Saturday), unlike the Cron mode. Example: `0 0 8 ? * 2#1`, the first Monday of the month at 8:00.
- **Once**: start date and time, no further occurrence after it.
- **Periodic**: daily, weekly (week interval and checked days), monthly (day of the month, or rank of a day / day type, month interval).
- **At startup**: one execution per bound workflow when the server starts, if the workflow and the schedule are active and within the defined period.

Periodic frequencies offer a fixed time or an interval in hours, minutes or seconds within a daily window. Window start and end are included. The period has a start date and an optional, inclusive end date. Weekly intervals are anchored on the Monday of the start week; monthly intervals on the start month.

A missing day (February 31, no fifth Monday) is skipped. "Weekday" means Monday to Friday, without public holidays. For the day, weekday and weekend categories, the rank applies to the matching dates of the month. Repeated frequencies skip times that do not exist at a daylight-saving change and use the first occurrence of an ambiguous time. A fixed time that does not exist is shifted by the Java time zone rules.

In a workflow's editor, check the definitions in **Workflow schedules**, then **Save**. Several definitions can be bound. They are kept in the YAML:

```yaml
id: daily-report
scheduleIds: [business-morning]
tasks:
  - id: prepare
    type: shell
    command: echo Hello
```

The workflow's legacy `cron` field remains available, in UTC; combined with `scheduleIds`, both sources trigger independently. Pausing the workflow suspends all its schedules. Missed occurrences already recorded are caught up one by one after a resume or a restart. Editing a definition recomputes its next occurrence from the moment the change is applied; do not use an edit as a backfill mechanism. Manual backfills remain limited to the built-in `cron` field.

The engine checks dates about every second. Executions may wait for an available worker. The progress of reusable schedules and the creation of the matching executions are recorded in the same transaction, and each occurrence has a unique key, so several servers sharing the database never queue the same slot twice. A schedule bound to a workflow must be unbound before it is deleted.

## Using the designer

- The palette groups the built-in tasks (Shell, HTTP), the jobs published by each connected application (green dot = online), plugins and subflows. Drag an item onto the canvas (a single click adds nothing); its name and id are made unique automatically.
- Drag the ● output of a task to another task to create a link. Click a link to choose its mode: **on success** (default), **on failure**, **always**, or delete it. Cycles are refused.
- Selecting a task opens its properties: a form generated from its type's schema (command, URL, job parameters…), execution settings (timeout, retries, condition, loop) and dependencies. The ƒx button of a parameter allows an expression: `${inputs.name}`, a calculation `${inputs.year + 1}` or a date function `${format(plusDays(today(), -1), 'yyyyMMdd')}` (see *Expressions* in the README). The condition field accepts `==`, `!=`, `&&`, `||` and the same functions, with suggestions.
- With nothing selected, the panel edits the workflow: name, description, default inputs, concurrency.
- Drag the background to pan, Ctrl + wheel to zoom, Shift + drag to select several tasks. Shortcuts: Delete, Ctrl+Z / Ctrl+Y, Ctrl+C / Ctrl+V / Ctrl+D, Ctrl+A. **Arrange** applies a layered automatic layout.
- Server validation runs while you edit; the task in error is flagged on the canvas. Node positions are saved with the workflow.

## API

`GET /api/executions/timeline?from=<ISO instant>&to=<ISO instant>&page=0&size=500` returns `{items, hasNext}`. The maximum period is 32 days, the maximum size 1,000. Permissions are applied before pagination. YAML definitions and execution parameters are left out of these responses; details remain available through the execution API.

`GET /api/schedules`, `POST /api/schedules`, `DELETE /api/schedules/{id}`, `POST /api/schedules/preview` and `GET /api/schedules/bindings/{workflowId}` expose the catalogue, the future occurrences and the persistent cursors. Session mutations keep the `X-Requested-With: hulotask-console` protection.

## Tests

Automated tests cover weekly and monthly intervals, monthly ranks, missing days, window and period ends, daylight-saving changes, five- and six-field cron, single occurrence, startup and pause, rejection of unknown references, pagination beyond 100 executions, and permissions / explicit denials.
