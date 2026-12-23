-- gt-orchestrator 0.3: namespaces. Resources of the default namespace keep their unprefixed keys, so
-- existing workflows, executions, grants and API clients are unchanged.

create table if not exists namespace (id varchar(255) not null primary key, description varchar(500),
    created_at timestamp(6) with time zone, version bigint not null);
insert into namespace (id, description, created_at, version)
    select 'default', 'Namespace par défaut', current_timestamp, 0 where not exists (select 1 from namespace where id = 'default');

alter table workflow add column if not exists namespace varchar(255) default 'default' not null;
alter table task_definition add column if not exists namespace varchar(255) default 'default' not null;
alter table schedule_definition add column if not exists namespace varchar(255) default 'default' not null;
alter table execution add column if not exists namespace varchar(255) default 'default' not null;

create index if not exists ix_workflow_namespace on workflow (namespace, id);
create index if not exists ix_task_definition_namespace on task_definition (namespace, id);
create index if not exists ix_schedule_namespace on schedule_definition (namespace, id);
create index if not exists ix_execution_namespace_created on execution (namespace, created_at);
