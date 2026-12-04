# ISSUE-002 Operate does not show documents uploaded by an RPA script

| | |
|---|---|
| Area | RPA worker (Robot library `Camunda`) × Operate |
| Versions | rpa-worker 1.3.3 (camunda_rpa 1.2.0, camunda_utils 1.3.0), Camunda 8.10.13 |
| Severity | Medium: evidence uploaded by a bot (screenshots, files) is invisible in Operate's Documents view and cannot be previewed |
| Status | Worked around in our script; fix belongs in the RPA library (or a more tolerant Operate schema) |

## Symptom

The RPA script uploads a screenshot with `Upload Documents` and returns the reference as `erpScreenshot`.
In Operate the variable is there under **All**, but the **Documents** filter says *No variables match your search*,
so there is no preview or download button. A document uploaded through the REST API (`document`) shows fine.

- Before: [issue-002-before-operate-ignores-rpa-document.gif](media/issue-002-before-operate-ignores-rpa-document.gif)
- After: [issue-002-after-operate-previews-rpa-document.gif](media/issue-002-after-operate-previews-rpa-document.gif) / [.mp4](media/issue-002-after-operate-previews-rpa-document.mp4) (Documents lists `erp-screen.png`, preview shows the ERP error screen)

## Reproduce

```bash
docs/issues/repro/repro.sh rpa docs/issues/repro/issue-002-before.robot run stark-INV-9001.pdf   # broken
docs/issues/repro/repro.sh rpa processes/invoice-approval/post-invoice-legacy-erp.robot run stark-INV-9001.pdf   # fixed
```

Open the instance in Operate → Variables → Documents. Instances used for the recordings: `2251799813719528`
(before, script `issue-003-before.robot`, which is the original script), `2251799813720153` (after).

## Root cause

Raw values ([issue-002-variable-values.txt](media/issue-002-variable-values.txt)):

```
before  "metadata":{..., "processInstanceKey":2251799813719528, ...}     <- number
after   "metadata":{..., "processInstanceKey":"2251799813720153", ...}   <- string
```

Operate decides whether a variable is a document with a zod schema
(`upstream/camunda/webapp/client/packages/camunda-api-zod-schemas/lib/8.10/document.ts`):
`processInstanceKey: z.string().nullable()`. Operate relaxes it to optional
(`operate/client/src/App/ProcessInstance/DocumentsView/documentInfo.ts`, `relaxedDocumentReferenceSchema`) but a
**number** still fails `safeParse`, so `parseDocumentVariable` returns `null` and the variable is filtered out
(`VariablesTable.tsx`). The RPA library writes the key as a JSON number; the REST API (and the OpenAPI spec, where
keys are strings) writes a string.

## Fix (what we did)

`processes/invoice-approval/post-invoice-legacy-erp.robot` normalises the reference before returning it:

```robot
${uploaded}=      Upload Documents    ${SHOT}
${first}=         Evaluate    $uploaded[0] if isinstance($uploaded, list) else $uploaded
${shot}=          Evaluate    {**$first, "metadata": {**$first["metadata"], "processInstanceKey": None if $first["metadata"].get("processInstanceKey") is None else str($first["metadata"]["processInstanceKey"])}}
Set Output Variable    erpScreenshot    ${shot}
```

## Proposed product fix

1. RPA library (`Upload Documents`): emit `processInstanceKey` as a string, like the REST API. One-line change, no
   customer action needed.
2. Operate: accept `z.union([z.string(), z.number()])` for keys in the relaxed schema, so references written by any
   client (connectors, SDKs, scripts) are recognised. Add a test with a numeric key.
3. Either way, a contract test between the RPA library output and `documentReferenceSchema` would have caught it.

Detours that turned out wrong: key order (we reordered keys first, no effect) and list vs single reference (Operate
accepts lists).
