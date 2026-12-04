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

The point worth making in an interview: *agreement between two independent sources is a better signal than a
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

## Brief (spec for project `07`)

### Context
A mid-sized trading company. Accountants receive supplier invoices by email and key them by hand into on-prem accounting
software **with no API** — only a Windows UI and an internal web portal. The AP team is `[?]` people, each invoice
takes `[?]` minutes, `[?]` invoices/month from `[?]` suppliers with `[?]` recurring layouts.

### Input
Invoice PDF (digital, not scanned — so the built-in **Fast Extract** can be used, without depending on an external AI
service), along with the PO number written on the invoice. PO data and the supplier table live in an internal DB (demo
version: pre-seeded Postgres).

### Target system
A simulated "accounting software" web UI that is nasty enough for the problem to be real: multi-step form, sessions
that expire, no clear error codes, and it **does** have a search field by invoice number (so read-before-write is
possible — this is a design choice, not a gift).

### Business rules (DMN)
Three-way match: invoice ↔ PO ↔ goods receipt. The decision table result is one of three:
`auto-post`, `needs-review`, `reject`. Inputs include the checks from section 1 plus amount-variance and
due-date thresholds.

### Flow
```
Email/upload PDF
  └─ IDP extract (Fast Extract, template per layout)
      └─ DMN three-way match ──┬─ auto-post ──→ RPA: read-before-write → enter into accounting
                               ├─ needs-review → Human task (Tasklist): fix fields → back to DMN
                               └─ reject ──────→ notify supplier, end
```

### The only metric worth measuring
**Straight-through-processing rate** — what % of invoices go through the whole flow without a human. Target
`[?]`%. But it must come with a condition: *at an error rate below `[?]`%*. Without that condition, 100% STP
can always be reached by dropping all checks — that is the central trade-off of the whole problem.

### Failure modes that must be handled
This is the part that makes this project different from a demo:

1. Worker dies after the robot has pressed Save, before the ack → **must not** create a duplicate journal entry.
2. The target system UI changes → an incident distinguishable from transient errors, and no spam of 200 incidents.
3. IDP misreads a field that the shape check does not catch, but the PO cross-check does.
4. The reviewer fixes fields and submits → the DMN runs again, rules are not skipped.
5. Duplicate invoice (supplier sends it twice) → dedup by natural key, not by document id.

### Deliberately out of scope
- No OCR of scanned images. Stay within digital PDFs to avoid buying any AI service.
- No real email ingestion; file upload is enough to prove the flow.
- No HA for the RPA worker. One robot, one session.

## Architecture: what has been verified from the 8.10 docs

| Component | Verified fact |
|---|---|
| IDP artifact | **IDP project** in Camunda Hub → *document extraction template* / *classification template*; publish as a connector template then attach to a task. Desktop Modeler does **not** support IDP |
| IDP in/out | Input `Document` is FEEL (e.g. `documents[1]`); output via *Result variable* or *Result expression*; connector throws error → can be caught with an error boundary event |
| IDP engine | Fast Extract (built-in, digital PDF), Multimodal, AWS Textract, Azure DI, GCP Document AI, ABBYY Vantage. Only Fast Extract needs no external service |
| RPA script | Robot Framework, **one script per task**, uses the `Camunda` library (`Camunda.Browser.Selenium`, `Camunda.FileSystem`) |
| RPA executor | **Standalone** binary running *outside* the Orchestration Cluster; client needs scopes `Zeebe` + `Secrets`; routed via `camunda.rpa.zeebe.worker-tags`, parallelism via `max-concurrent-jobs` |
| RPA BPMN | Task type **Run RPA Script** + script id. Input variables mapped automatically; output variables via `Set Output Variable`; files via `Download Documents` / `Upload Documents` |
| RPA error | `Throw BPMN Error` → BPMN error instead of incident; **cannot be caught in the script**, always stops the script and runs `[Teardown]` |

Not yet verified, must check before coding: the job type string the RPA worker subscribes to, the full schema of the
IDP response, and whether any OpenAI-compatible endpoint can be used instead of a cloud provider.

### Current infrastructure vs required infrastructure (checked 01/12/2026)

The current stack — both local and VPS — is **a single** `camunda/camunda:8.10.12` container. Checked inside the
image: 524 jars, **none** matching `connector|idp|rpa`; listening ports only 8080 / 9600 / 26500-26502.
Zeebe, Operate, Tasklist, Identity, the DMN engine and document handling (the `documents` folder) are included.

Worth noting: **Fast Extract needs no external AI service, but it still needs infrastructure we don't have yet** —
every connector must run in the connectors runtime (`camunda/connectors-bundle`), and authoring
IDP requires Web Modeler (Desktop Modeler does not support IDP). Neither is in the
image above.

| Component | If writing our own extraction worker | If using the IDP connector |
|---|---|---|
| `camunda/connectors-bundle` | not needed | **needed** (+1 JVM) |
| Web Modeler (3 containers + Postgres) | not needed | **needed** to author, or use Hub SaaS |
| RPA worker (standalone binary + headless Chrome) | **needed** | **needed** — the heaviest part |
| Postgres for PO + supplier table | needed | needed |
| Fake "accounting system" web UI to scrape | needed | needed — write it ourselves |
| DMN file, Camunda form, user review | needed | needed — nothing to install |
| Lib to read text from PDF | **needed** → breaks the repo's zero-dependency rule | no |

**Blocker to check first:** how the RPA worker authenticates. The cluster runs **basic auth**;
the RPA docs say the client needs scopes `Zeebe` + `Secrets` — that is OIDC client credentials language. If the
worker requires OIDC, the auth method of a cluster that is running fine would have to change. Haven't found a docs page
that documents this property; the way to check is to read the default `application.yml` in the `camunda/rpa-worker` repo.

**Memory:** the VPS has 3217MB available, **no swap**, Camunda already capped at 2g. The IDP product path does not
fit. So `07` should be built on the local machine; `06` already covers proving a real deploy.

### The contract of an element template, read directly in Hub (01/12/2026)

Creating an IDP project in Hub is **blocked**: the Create button is disabled, reason *"No deployment environments
available — A deployment environment must be assigned to the workspace to use IDP projects"*, along with
*"AWS must be configured for the cluster before continuing"*. So an IDP project is not a standalone design-time
artifact; it must be attached to a cluster.

But the `Extract Text from Document with AWS Textract` template **is available** in the element template
picker. Attaching it to a service task and reading it, the contract has exactly 7 sections:

| Section | Field | Notes |
|---|---|---|
| Template | Applied / Change / Unlink / Remove | pins the task to template id + version |
| Authentication | `defaultCredentialsChain` \| `credentials`; Access key; Secret key | "Access key must not be empty." |
| Configuration | Region | "Region must not be empty." |
| Input document | Document location `UPLOADED` (From Process or URL) \| `S3`; bucket; name; version | sub-fields shown per enum |
| Operation configuration | Execution type `ASYNC`/`SYNC`/`POLLING`; Analyze tables/form/signatures/layout/queries; Query; Response format `JSON`/`DOCUMENT` | |
| Output mapping | Result variable; Result expression (FEEL required) | |
| Error handling | Error expression (FEEL required) | |
| Retries | Retries; Retry backoff (ISO-8601); Job timeout (ISO-8601) | |

Four takeaways:

1. **Validation belongs to the template, not the engine.** The error message shows in the modeler and the task wears
   a red badge *before deploy*; Zeebe does not yet know the task exists.
2. **Every field has an `fx` button** — the contract also declares which fields may be dynamic FEEL.
3. **Retries / Retry backoff / Job timeout are three text fields.** Exactly the things `06` had to code itself. But
   **there is no field called idempotency** — that is the seam Camunda does not close.
4. The Query field has the placeholder *"What is the IBAN in the invoice?"*, and Document location accepts
   `From Process or URL`. That means **asking a document questions is doable with a regular connector, without an
   IDP project** — opening a third path for `07`.

The org catalog is empty, with *"Connect a Git repository to set up your catalog"*: an element
template in Hub is a JSON file living in your own Git repo. The contract is literally a file.

## Honest limits to state upfront

- **The RPA worker is not sandboxed.** Scripts run with the worker's OS permissions, HTTP API listening on port 36227.
  A robot that both drives a browser and has file system access is a real blast radius — on a VPS running
  other things it has to be isolated, not just "one more container".
- The target system is my own simulation, so it is "fragile in a controlled way". A real UI is even worse.
- STP measured on a self-generated invoice set → the number speaks to the *mechanism*, not to *model accuracy*.
- The IDP version using Fast Extract can only read digital PDFs; scanned invoices are a different problem, needing a provider.
