-- leo-idp-hub schema. Plain types so the same script runs on PostgreSQL and on H2 (tests).
create table idp_project (
  id              uuid primary key,
  name            varchar(120) not null,
  description     varchar(500),
  extractor_type  varchar(20)  not null,
  model_id        varchar(60)  not null,
  created_by      varchar(120),
  created_at      timestamp with time zone not null,
  updated_at      timestamp with time zone not null
);

create table idp_field (
  id          uuid primary key,
  project_id  uuid not null references idp_project(id) on delete cascade,
  position    int  not null,
  name        varchar(80)  not null,
  field_type  varchar(20)  not null,
  prompt      varchar(1000) not null,
  required    boolean not null,
  constraint uq_field_name unique (project_id, name)
);

create table idp_document (
  id            uuid primary key,
  project_id    uuid not null references idp_project(id) on delete cascade,
  file_name     varchar(255) not null,
  content_type  varchar(100) not null,
  size_bytes    bigint not null,
  content       bytea not null,
  uploaded_by   varchar(120),
  uploaded_at   timestamp with time zone not null
);

-- Expected values per document, as a JSON object {fieldName: value}.
create table idp_test_case (
  document_id     uuid primary key references idp_document(id) on delete cascade,
  expected_json   text not null,
  updated_by      varchar(120),
  updated_at      timestamp with time zone not null
);

-- Every extraction run through the cluster (test runs and validation runs).
create table idp_extraction_run (
  id                    uuid primary key,
  project_id            uuid not null references idp_project(id) on delete cascade,
  document_id           uuid not null references idp_document(id) on delete cascade,
  model_id              varchar(60) not null,
  extractor_type        varchar(20) not null,
  status                varchar(20) not null,
  raw_json              text,
  normalized_json       text,
  error                 varchar(2000),
  total_tokens          int,
  latency_ms            bigint,
  process_instance_key  varchar(30),
  started_by            varchar(120),
  started_at            timestamp with time zone not null
);

create table idp_template_version (
  id              uuid primary key,
  project_id      uuid not null references idp_project(id) on delete cascade,
  version         int not null,
  template_id     varchar(150) not null,
  template_json   text not null,
  model_id        varchar(60) not null,
  extractor_type  varchar(20) not null,
  accuracy        double precision,
  published_by    varchar(120),
  published_at    timestamp with time zone not null,
  constraint uq_template_version unique (project_id, version)
);

create table idp_process_deployment (
  id                       uuid primary key,
  template_version_id      uuid not null references idp_template_version(id) on delete cascade,
  process_id               varchar(120) not null,
  process_name             varchar(200) not null,
  process_definition_key   varchar(30) not null,
  process_version          int not null,
  bpmn_xml                 text not null,
  deployed_by              varchar(120),
  deployed_at              timestamp with time zone not null
);
