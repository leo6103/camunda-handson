-- The last validation and the last model comparison of a project, kept so a page reload does not lose them.
create table idp_validation (
  id uuid primary key,
  project_id uuid not null references idp_project(id) on delete cascade,
  kind varchar(10) not null,            -- VALIDATE | COMPARE
  result_json text not null,
  created_by varchar(120),
  created_at timestamp with time zone not null default now()
);
create index idx_validation_project on idp_validation(project_id, kind, created_at desc);

-- Documents sent through a generated process (not samples) and the run that tracks the instance.
alter table idp_document add column source varchar(10) not null default 'SAMPLE';
alter table idp_extraction_run add column deployment_id uuid;
