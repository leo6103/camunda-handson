-- Field rules beyond the type (STRING fields): a regex and a list of allowed values (JSON array).
alter table idp_field add column pattern varchar(300);
alter table idp_field add column allowed_values varchar(2000);

-- What kind of extraction a run was, and what a reviewer did with it. Existing runs were all made by a person.
alter table idp_extraction_run add column kind varchar(10) not null default 'EXTRACT';
alter table idp_extraction_run add column reviewed_by varchar(120);
alter table idp_extraction_run add column reviewed_at timestamp with time zone;
alter table idp_extraction_run add column corrections_json text;
