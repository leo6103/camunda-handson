# Issues found while building the first invoice process (IDP + RPA)

Each file: symptom, how to reproduce, logs, root cause traced to source or logs, what we did, and the fix we would
propose for the product. Recordings are in `media/` (before = bug, after = with our fix or mitigation).

| # | Area | Issue | Status | Evidence |
|---|---|---|---|---|
| [001](ISSUE-001-hub-idp-extracting-stuck-token-expiry.md) | Hub IDP | "Extract document" spins forever once the user's token has expired: Hub's job worker holds a user token and is recreated by age, not by token expiry | Mitigated (1 h token for Hub); root fix in Hub | video before/after, Hub log, job state |
| [002](ISSUE-002-operate-ignores-rpa-document-references.md) | RPA × Operate | Documents uploaded by an RPA script are invisible in Operate: `processInstanceKey` is a number, Operate's schema wants a string | Worked around in script; fix in RPA library or Operate | GIF before, video after, raw values |
| [003](ISSUE-003-bpmn-error-drops-rpa-outputs-NOT-A-BUG.md) | RPA | "BPMN error drops RPA outputs" | **Not a bug** (our wrong assumption, disproved by repro) | repro instance |
| [004](ISSUE-004-hub-rpa-template-not-found.md) | Hub × RPA | Self-managed Hub shows "Template: Not found" for RPA tasks (template not shipped, release asset has no version) | Worked around (published template, version pinned) | video before/after |
| [005](ISSUE-005-rpa-worker-idle-without-client-enabled.md) | RPA worker | Worker starts healthy but never takes jobs without `CAMUNDA_CLIENT_ENABLED=true` | Fixed in compose | worker logs before/after |
| [006](ISSUE-006-extraction-error-reason-lost.md) | Modelling × IDP | Extraction failure reason never reaches the clerk (`errorMessageVariable` is Camunda 7, silently ignored) | Fixed in model | video before/after |
| [007](ISSUE-007-candidate-groups-string-incident.md) | Modelling | `candidateGroups` FEEL returning a string raises an incident | Fixed; live instances recovered by migration + retry | video before/after, migration log |
| [008](ISSUE-008-hub-flags-its-own-idp-template-secrets.md) | Hub IDP | Hub warns about the secret format of the template it generated | Kept (documented decision) | video |

## Reproduce

These were found on the first version of the demo, an invoice *approval* process (DMN routing, approvers, RPA posting
into the legacy ERP), since replaced by the leaner `processes/invoice-intake`. The repro scripts drive that process:
check out the commit before it was removed (`git checkout fd6ded4~1`) to run them. The findings themselves still hold
for Camunda 8.10.

Broken variants are deployed **next to** the real process under their own ids, so nothing real is replaced:

```bash
docs/issues/repro/repro.sh rpa docs/issues/repro/issue-002-before.robot run stark-INV-9001.pdf   # 002
docs/issues/repro/repro.sh idp - start vandelay-corrupt-scan.pdf                                 # 006 + 007
docs/issues/repro/issue-001-token-lifespan.sh 120                                                # 001 (restore with 3600)
docs/issues/repro/frames-to-mp4.sh out.mp4 frame1.jpg frame2.jpg ...                             # stitch screenshots
```

Process ids: `invoice-approval-repro-rpa`, `invoice-approval-repro-idp` (v1 broken, v2 fixed). RPA script id:
`post-invoice-legacy-erp-repro`.
