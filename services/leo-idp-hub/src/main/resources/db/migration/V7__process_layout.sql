-- The shape of a generated process: MINIMAL (extract, then "ready" or "needs a check", nothing else) or REVIEW
-- (extract, then a "Review extraction" user task for flagged or failed documents). Earlier processes were REVIEW.
alter table idp_process_deployment add column layout varchar(10) not null default 'REVIEW';
