-- New roles. Workflows: NONE, READER, WRITER, or ADMIN on whole namespaces. Executions: NONE, READER, RUN.
-- Databases created by the 0.1 release (Hibernate) have check constraints, which refuse the new roles.
alter table app_user drop constraint if exists app_user_role_check;
alter table user_resource_grant drop constraint if exists user_resource_grant_workflow_role_check;
alter table user_resource_grant drop constraint if exists user_resource_grant_execution_role_check;

-- The administrators of the platform become super administrators.
update app_user set role = 'SUPER_ADMIN' where role = 'ADMIN';

-- "Run" on workflow definitions only gave read access.
update user_resource_grant set workflow_role = 'READER' where workflow_role = 'RUN';
-- An administrator of a single workflow becomes its writer; ADMIN stays on namespaces (finance.*, *).
update user_resource_grant set workflow_role = 'WRITER' where workflow_role = 'ADMIN' and workflow_id <> '*' and workflow_id not like '%.*';
-- "Admin" on executions gave nothing more than "Run"; writers and administrators run their workflows.
update user_resource_grant set execution_role = 'RUN' where execution_role = 'ADMIN' or workflow_role in ('WRITER', 'ADMIN');
