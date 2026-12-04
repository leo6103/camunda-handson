# ISSUE-003 "A BPMN error from an RPA script drops its output variables" (not a bug)

| | |
|---|---|
| Area | RPA worker |
| Status | **Closed, not reproducible.** Our earlier conclusion was wrong; kept here so nobody re-learns it |

## What we believed

While wiring the screenshot, the refused invoices showed no screenshot in Operate's Documents view. We concluded
that `Throw BPMN Error` discards variables set earlier with `Set Output Variable` / `Upload Documents … variableName`,
and changed the script to pass the reference again inside the error variables. The README said so.

## What the repro showed

`docs/issues/repro/issue-003-before.robot` is the original script (output set only through
`Upload Documents    ${SHOT}    erpScreenshot`, error variables only `erpError`):

```bash
docs/issues/repro/repro.sh rpa docs/issues/repro/issue-003-before.robot run stark-INV-9001.pdf
```

Instance `2251799813719528`: `erpScreenshot` **is** present at the process scope after the BPMN error (it reached
the boundary event's output mapping), so the worker does hand outputs over with the error. The screenshot was
missing from the Documents view only because of [ISSUE-002](ISSUE-002-operate-ignores-rpa-document-references.md).

## Lesson

Reproduce before writing the root cause down. Passing the reference inside the error variables is harmless and
explicit, so the script keeps it, but the README no longer claims the worker drops outputs.
