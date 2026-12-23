-- Jobs published by applications get a namespace and a display name. Existing jobs stay in the default
-- namespace, whose jobs are shared by every namespace.
alter table job_definition add column if not exists namespace varchar(255) default 'default' not null;
alter table job_definition add column if not exists label varchar(200);
create index if not exists ix_job_definition_namespace on job_definition (namespace, name);
