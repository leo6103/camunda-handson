-- Publishing to Camunda Hub (its public API v2): where this project's element template lives in Hub,
-- and which Hub version each of our versions became.
alter table idp_project add column hub_project_key varchar(64);
alter table idp_project add column hub_file_key varchar(64);
alter table idp_template_version add column hub_version_key varchar(64);
alter table idp_template_version add column hub_synced_at timestamp with time zone;
alter table idp_template_version add column hub_error text;
