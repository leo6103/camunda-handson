# Context & brief: IDP + RPA

This doc **sets its own brief** before any code: build the context of a real problem, settle the scope, and only then
decide what to build. The last part is the `brief` used as the spec for project `07`.

## Why these three things exist

One read-through and the hard part is obvious:

- **RPA exists because the target system has no API.** It drives the UI like a person: find the field, click, type. Direct
  consequences — no contract (the UI changes and it breaks), no transaction (no rollback), no
  idempotency key, and it keeps state in the wrong place (a browser session).
- **IDP exists because the input is documents, not data.** A PDF is pixels + text; the business needs
  fields. That transformation is *inference*, not parsing. An inference step always needs an
  "I'm not sure" branch, and that branch leads to a human.
- **Orchestration exists because both steps above are unreliable.** When a flow has a
  probabilistic step and a fragile step, something has to hold state across retries, human review and compensation.
  That is Camunda's job; it does not make IDP or RPA any better, it makes them *usable*.

In short: the value is not in being able to call IDP or run a robot. It lies in the **seams**.

## Four genuinely hard seams

### 1. IDP gives you values, not confidence

The Camunda 8.10 docs I read have **no** runtime confidence score — not per-field, not
per-document. The only thing there is a design-time *validation status* (Pass / Caution / Fail, checked
against saved test cases). Meaning "confidence < 0.9 then route to a human" **is not a config
field**; it is something you have to design yourself.

So where does the "not sure" signal come from? Three sources, increasingly strong:

| Source | Example | Why it can be trusted |
|---|---|---|
| Shape check | missing required field, date that will not parse | cheapest, catches crude errors |
| Internal consistency | line items sum = total stated on the invoice? VAT = tax rate × base? | an arithmetically correct document was usually read correctly |
| Cross-check against the system of record | invoice total vs PO total, supplier tax ID vs supplier table | **strongest** — two independent sources agree |

The key point: *agreement between two independent sources is a better signal than a
self-reported model confidence score.* A model can report 95% while being right 72% of the time — it grades itself. But
"the total on the PDF matches the total in the PO" cannot lie.

And because those three groups of checks are *business rules that change often*, they belong in **DMN**, not in the worker.

### 2. The robot does not accept an idempotency key

Project `06` solves at-least-once by sending an idempotency key to the payment API. Here the
robot clicks "Save" in the accounting software UI. The worker dies between the click and the ack. Zeebe hands
the job out again. Now what?

General statement: **idempotency is a property of the receiver, not of the caller.** With an
API you can usually negotiate it. With RPA you cannot, so you have to *synthesize* it yourself:

- **Read-before-write** — the robot first looks up the natural key (invoice number + supplier) in the target system;
  if found, it returns "already posted" and does not post again. This is the only correct answer in the general
  case. Condition: the target system must be **searchable** by that key.
- If it cannot be searched by that key, write the natural key into a field you can read back (a
  reference field, a note) and then search on that field.
- If neither is possible, that step **cannot be idempotent**. Then don't force it; turn it into a
  *checkable* step: park the instance for a human to confirm. Many real companies choose this —
  accept duplicates and reconcile later. Saying so plainly is still better than pretending it is solved.

### 3. Robot errors come in two kinds, and only the orchestrator can tell them apart

`Throw BPMN Error` is a keyword in the `Camunda` library, callable from inside a script → produces a BPMN error
instead of an incident. But the docs state clearly: *"A BPMN error cannot be caught in the script. It always
stops the script execution and initiates the teardown procedure."* The script can throw, but cannot catch.
So error semantics belong to the process, not to the robot.

The boundary has to be drawn yourself:

| What happens | Kind | Who handles it |
|---|---|---|
| Target system times out, network glitch | transient | retry + backoff, the robot knows nothing |
| The target system rejects this invoice (supplier locked, accounting period closed) | **business outcome** | `Throw BPMN Error` → dedicated handling branch |
| Selector no longer exists, UI layout changed | **genuinely broken** | incident — and this incident means the *whole batch* will fail, not just this instance |

The third kind is the only one worth paging a person at 2 a.m. for. An RPA system that cannot tell
these three kinds apart will create 200 identical incidents, and then nobody reads them anymore.

### 4. Documents are assets, not variables

The process carries a *document descriptor*, not bytes. The robot calls `Download Documents` to get
the actual file. That keeps variables small, and the PDF stays out of the engine's state. IDP limits
to remember: **PDF only, no password, max 4MB**, cluster 8.7 or later.

## Choosing a domain

Selection axis: which problem forces *both* parts to be hard, and has enough internal ground truth to make section 1 work?

| Domain | Documents | Target system without API | Assessment |
|---|---|---|---|
| **Supplier invoices → accounting software (AP)** | invoice PDF, many layouts | on-prem accounting | ✅ **pick this one** — has the PO as a system of record to cross-check; has three-way match rules → DMN; clear metric |
| KYC files → core banking | ID cards, residence documents | legacy core banking | Real, but fake data still has the shape of PII — don't want it in a public repo |
| Insurance claims | form + photos + receipts | legacy claims | Photos are not PDF → outside IDP limits; assessment rules are too domain-specific |
| Customs declarations | B/L, packing list | web declaration portal | A web portal is the classic RPA case, but **there is no internal ground truth** to cross-check → section 1 is stuck |

The reason for choosing AP, in short: it is the only domain in the table with a **system of our own** (the PO)
to cross-check extraction results against. That is exactly what makes the confidence problem solvable without needing
the model to grade itself.

---

## What was built

The first version of this brief became an approval process (DMN routing, approvers, RPA posting). It has since been
cut back to the part that matters most, building the extraction template, in `processes/invoice-intake`: one template
("Supplier invoice", five fields named like the RPA script inputs), a minimal generated process (extract, then *Data
ready* / *Needs a check* / *Extraction failed*) and a corpus with an answer sheet. The RPA posting into the legacy
ERP is kept ready in `processes/invoice-intake/rpa/` as the next step on the *Data ready* path. The cross-checks of
section 1 (PO lookup, line-item sums) are not implemented yet: today the signals are the field rules, the verified
quotes and the token probability (see `services/leo-idp-connector`).
