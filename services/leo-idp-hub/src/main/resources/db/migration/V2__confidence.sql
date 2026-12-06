-- Review threshold per project (token probability below it sends a value to a person), and the
-- per-field evidence/confidence returned by the leo:idp-extract connector for each run.
alter table idp_project add column confidence_threshold double precision not null default 0.9;
alter table idp_extraction_run add column details_json text;
