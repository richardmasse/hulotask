-- Workflows and library tasks get a display name. The id of a new one is derived from it; existing ids do not change.
alter table workflow add column if not exists name varchar(120);
alter table workflow alter column description type varchar(500);
alter table task_definition add column if not exists name varchar(120);
alter table task_definition add column if not exists description varchar(500);
