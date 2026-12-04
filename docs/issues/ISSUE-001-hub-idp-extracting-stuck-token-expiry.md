# ISSUE-001 Hub IDP "Extract document" spins forever once the user's token has expired

| | |
|---|---|
| Area | Hub (closed source) IDP project → test extraction |
| Versions | Hub 8.10.9 self-managed, Keycloak 26 (OIDC), Camunda 8.10.13 |
| Severity | High for the IDP authoring loop: the main "try it on a document" action hangs with no error, and the page then blocks navigation ("Extraction in progress") |
| Status | Mitigated (token lifespan for Hub's client); root fix belongs in Hub |

## Symptom

In an IDP project, *Extract data → Extract document* shows **Extracting…** and never finishes. No toast, no error.
Leaving the page asks "Extraction in progress. Navigating away will result in a loss of extraction results."
Later attempts sometimes work again (after ~5 minutes), which makes it look random.

- Before: [issue-001-before-hub-extracting-stuck.mp4](media/issue-001-before-hub-extracting-stuck.mp4)
  (run 1 OK, run 2 OK, run 3 at 08:13:21 spins > 60 s, then the leave-page dialog)
- After: [issue-001-after-hub-extracting-ok.mp4](media/issue-001-after-hub-extracting-ok.mp4)
  (same timing with the mitigation: both runs finish in ~5 s)
- Logs and instance state: [issue-001-before-hub.log](media/issue-001-before-hub.log),
  [issue-001-after-hub.log](media/issue-001-after-hub.log)

## Reproduce (deterministic, ~5 minutes)

```bash
docs/issues/repro/issue-001-token-lifespan.sh 120      # Hub's Keycloak client: 120 s access tokens
```

1. Log out of Hub and back in (new 120 s token).
2. Wait until Hub's current IDP job worker is older than 5 minutes (log line `is stale (older than 5 minutes), recreating`).
3. *Extract document* → OK. This recreates the worker **with the user's current token**.
4. Wait > 120 s (token expired; worker only 2 minutes old, so not "stale").
5. *Extract document* → the next requests after the in-flight long poll ends spin forever.

Restore: `docs/issues/repro/issue-001-token-lifespan.sh 3600`, cancel the stuck temp instance
(`POST /v2/process-instances/{key}/cancellation`), reload Hub.

## Root cause (from Hub's logs and the cluster state)

Hub's test extraction deploys a temp process `unstructured_document_extraction_process`. Its first job is the IDP
connector (runs in the connectors runtime, finishes in seconds). Its second job, `idpExtractionProcessComplete`, is
handled **inside Hub** by a job worker (`idpExtractionProcessCompleteWorker`) that Hub creates with the cluster
authentication `BEARER_TOKEN`, i.e. **the token of the user who triggered the extraction**.

```
08:09:34 Job worker of type 'idpExtractionProcessComplete' ... is stale (older than 5 minutes), recreating
08:09:39 Completing job via job worker 'idpExtractionProcessCompleteWorker' ...     <- run 1
08:12:02 Completing job via job worker ...                                          <- run 2 (in-flight long poll)
08:12:32 WARN Failed to activate jobs for worker idpExtractionProcessCompleteWorker
         io.grpc.StatusRuntimeException: UNAUTHENTICATED: Invalid bearer token     <- token expired
08:13:21 Job worker ... already exists and polling                                  <- run 3: not stale, reused
...      connector job COMPLETED, idpExtractionProcessComplete job CREATED forever
```

So Hub decides whether to recreate its worker by **worker age (5 minutes)**, not by **token expiry**. Whenever the
user's token has less than 5 minutes left when the worker is (re)created, every extraction between token expiry and
the worker's 5-minute mark hangs. With Keycloak's default 300 s access tokens that is the normal case, which is why it
happened on our first try.

## Fix (what we did)

- `scripts/keycloak-clients.sh`: give only Hub's client (`web-modeler`) a 3600 s access token lifespan. The window now
  only opens when a user's token is within its last 5 minutes at the moment the worker is recreated (rare).
- Recovery runbook in `platform/README.md`: cancel the stuck temp instance, reload, retry after 5 minutes.

This is a mitigation, not a fix: longer tokens are a security trade-off, and the window still exists.

## Proposed product fix (Hub)

1. Background job workers must not hold a user's bearer token. Use a credentials provider that refreshes (the user's
   refresh token, or a Hub service client for the cluster), or
2. recreate the worker on `UNAUTHENTICATED` (and when the token's `exp` is earlier than now + poll timeout), not only by
   age, or
3. complete the extraction from the request path: the UI already polls `getProcessInstanceVariables`; Hub could read
   the result from there and not need a job worker at all.
4. UX: time out the spinner with an actionable error ("result not received, retry") instead of blocking navigation.
