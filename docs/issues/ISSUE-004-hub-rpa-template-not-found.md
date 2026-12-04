# ISSUE-004 Hub (self-managed) shows "Template: Not found" for RPA tasks

| | |
|---|---|
| Area | Hub modeler × RPA connector template |
| Versions | Hub 8.10.9 self-managed, rpa-worker release 1.3.3 |
| Severity | Medium: a customer who models an RPA task outside Hub (Desktop Modeler, code, docs) opens it in Hub and gets no RPA properties panel, only *Unlink / Remove* |
| Status | Worked around (template uploaded + published); product fix proposed |

## Symptom

A service task with `zeebe:modelerTemplate="camunda.connectors.rpa"` shows **Template: Not found** in Hub; the
properties panel says *"The template applied was not found. Therefore, its properties cannot be shown. Unlink to
access the data."* Searching the element catalog for "RPA" returns nothing.

- Before: [issue-004-before-hub-rpa-template-not-found.mp4](media/issue-004-before-hub-rpa-template-not-found.mp4)
- After: [issue-004-after-hub-rpa-template-applied.mp4](media/issue-004-after-hub-rpa-template-applied.mp4)
  (RPA CONNECTOR, *Template: Applied*, groups Script / Worker / Pre-run / Post-run / Input)

## Root cause

1. Self-managed Hub does not ship the RPA connector element template; it is only a release asset of
   `camunda/rpa-worker` (`rpa-connector-1.3.3.json`).
2. That asset has **no `version` field**. Hub publishes it as version 1, and then only matches BPMN elements that
   carry `zeebe:modelerTemplateVersion="1"`. An element without the version attribute still shows *Not found*
   after publishing.

## Fix (what we did)

- `processes/invoice-approval/rpa-connector-1.3.3.json`: the release asset plus `"version": 1`, uploaded to the
  project and **Publish → Publish to workspace** (Hub's publish dialog also warns that the template references a
  linked resource that must be deployed to every cluster).
- `invoice-approval.bpmn`: `zeebe:modelerTemplate="camunda.connectors.rpa" zeebe:modelerTemplateVersion="1"`.

## Proposed product fix

1. Ship the RPA connector template with self-managed Hub (it already ships the IDP and other connector templates).
2. Give the released template a `version` so Desktop Modeler and Hub agree on it.
3. When a template id is unknown, offer "find in catalog / upload template" instead of only *Unlink*.
