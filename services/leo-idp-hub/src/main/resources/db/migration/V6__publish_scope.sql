-- Where a version was published in Camunda Hub, like Hub's Publish menu: WORKSPACE (a version of the file in the
-- Hub project only) or ORGANIZATION (shared resources: in "Choose element template" for everyone). Earlier versions
-- were all published organization-wide.
alter table idp_template_version add column hub_scope varchar(12) not null default 'ORGANIZATION';
