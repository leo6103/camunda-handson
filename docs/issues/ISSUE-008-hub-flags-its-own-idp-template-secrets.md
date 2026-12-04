# ISSUE-008 Hub warns about the secret format of the IDP template Hub itself generated

| | |
|---|---|
| Area | Hub IDP publish × Hub linter |
| Versions | Hub 8.10.9 self-managed |
| Severity | Low (warning), but confusing: the customer did nothing wrong |
| Status | Kept as is (documented decision); product fix proposed |

## Symptom

A BPMN that applies the published IDP template "Invoice header fields" shows two warnings on the extract task:

```
Property <source> uses legacy secret expression format {{secrets.SECRET}}, migrate to camunda.secrets format
```

Recording: [issue-008-hub-flags-its-own-template-secrets.mp4](media/issue-008-hub-flags-its-own-template-secrets.mp4).

## Root cause

The template Hub generates on **Publish** (stored in `hub-db`, table `files`, type `CONNECTOR_TEMPLATE`) hard-codes
`ai.openAiEndpoint = {{secrets.IDP_OPENAI_COMPATIBLE_ENDPOINT}}` and `ai.openAiHeaders = {{secrets.IDP_OPENAI_COMPATIBLE_HEADERS}}`.
Hub's own linter treats that format as legacy and suggests `camunda.secrets.X`.

The two formats are resolved in different places:

| Format | Resolved by | Secret lives in |
|---|---|---|
| `{{secrets.X}}` | connector runtime (`EnvironmentSecretProvider`, prefix `CONNECTORS_SECRET_`) | env of the connectors container |
| `camunda.secrets.X` | orchestration cluster (`CentralStoreSecretProvider`) | the cluster's secret store |

## Decision (what we did)

Keep `{{secrets.*}}`: our IDP secrets are connector env vars (`.env.connectors`, written by `scripts/deploy.sh`),
and changing the format by hand would diverge from the template Hub regenerates on every publish.

## Proposed product fix

Generate the IDP template in the format the cluster's secret setup expects (or let the IDP project pick
"cluster secret store" vs "connector env" in its settings), and silence the warning for templates Hub produced.
