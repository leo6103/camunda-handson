-- The connector's error code of a failed run (PDF_UNREADABLE, NO_TEXT_LAYER, UNSUPPORTED_DOCUMENT, OPENAI_ERROR, ...),
-- next to its message: the review screen tells a damaged file from a scan from a model error.
alter table idp_extraction_run add column error_code varchar(40);
-- runs that failed before the code was kept: recognise the connector's messages
update idp_extraction_run set error_code = 'PDF_UNREADABLE' where status = 'FAILED' and error like 'Failed to read the PDF%';
update idp_extraction_run set error_code = 'NO_TEXT_LAYER' where status = 'FAILED' and error like '%no text layer%';
update idp_extraction_run set error_code = 'UNSUPPORTED_DOCUMENT' where status = 'FAILED' and error like '%reads PDFs only%';
update idp_extraction_run set error_code = 'OPENAI_ERROR' where status = 'FAILED' and error like 'OpenAI answered%';
