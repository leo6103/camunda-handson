# IDP + RPA feature gaps in Camunda 8.10 (enterprise view)

Status: draft for owner review · Researched: 2026-12 · Baseline: hands-on self-managed Camunda 8.10, plus public docs.

Legend for **Gap**: `none` = Camunda covers it · `partial` = some of it exists, or it can be built by hand in BPMN ·
`missing` = no product feature found · `announced` = in Camunda release notes or roadmap but not in our 8.10 install ·
`unverified` = could not confirm either way. Evidence IDs (`[C1]`, `[V7]`, ...) point to the Sources list at the end.

## 1. Summary

Camunda 8.10 has a solid **design-time** story for IDP: a Hub project, extraction and classification templates, a
choice of providers and engines, test cases, versioning and publishing as an element template. For RPA it has
Robot Framework scripts in Hub plus a standalone worker. What enterprises buy from IDP/RPA specialists (UiPath,
Automation Anywhere, ABBYY, Hyperscience, Rossum, AWS/Azure/Google) is mostly the **run-time loop** around that.
For IDP that loop means confidence-gated human validation with the source highlighted, typed and validated fields,
corrections that feed back into evaluation, splitting and redaction, and STP / error / cost metrics. For RPA it means
a bot fleet view, credential vaults, run artifacts (screenshots, video, logs) attached to the failing run, recorders
and self-healing selectors, attended bots, and now computer-use agents. Analysts back this up. Forrester (2026) calls
human-in-the-loop "essential for most production deployments" and says buyers want a separate model per function
[M2]. Gartner's IDP Critical Capabilities list ModelOps, secure handling, and workflow governance [M1]. Gartner also
frames computer-use agents as a complement to RPA, not a replacement yet [M4]. Camunda's own strength (BPMN,
Tasklist, Operate, the 8.10 agent control plane) means most gaps can ship as **thin product slices on top of what
exists**, not as a new product. The biggest gaps are in the review loop and run-time observability, not in
extraction quality.

## 2. Gap tables

### 2.1 IDP

| Feature | Why enterprises need it | What Camunda 8.10 has today | Gap | Evidence |
|---|---|---|---|---|
| Confidence-gated human validation ("validation station") | Only uncertain fields should go to people; that is how STP is bought | Structured extraction returns per-field confidence; unstructured (LLM) returns none. No review UI; you must model a user task + form by hand [C3] | missing | [V1] [V6] [V7] [V23] [C2] |
| Per-field confidence thresholds in the template | Lets business owners tune the accuracy/cost trade-off without code | Not in the template; you write FEEL conditions yourself, and only for structured extraction | missing | [V6] [V7] [V9] |
| Source grounding / explainability (page, bounding box, text span per value) | Reviewers and auditors must see *where* a value came from | Not returned by the connector (`extractedFields` + token/latency metadata only). Engines such as Azure DI return polygons, but they are not surfaced | missing | [V2] [V7] [V8] |
| Typed fields and validation (date, number, enum, regex, required, cross-field rules) | Business rules catch more errors than model confidence does (UiPath advises rules first) | Field = name + free-text prompt; types are not enforced. Rules possible downstream in FEEL/DMN | partial | [V1] [C1] [C10] |
| Table / line-item extraction | Invoices, POs and claims are mostly line items | Docs: tables extracted by prompt into a JSON array (or CSV); structured mode shows table min/avg confidence. No dedicated line-item editor or review UX observed | partial | [C1] [C2] |
| Classification | Route mixed inbound documents to the right template | LLM classification template exists | none | [C1] |
| Splitting multi-document PDFs (packets) | Lending, insurance and onboarding arrive as one PDF with many docs | No splitter found in docs or Hub | missing (unverified) | [V3] [V4] [V5] |
| Multi-format intake (images, TIFF, Office, email) and large files | Real inboxes are not just small PDFs | PDF only, max 4 MB, no password-protected PDFs | partial | [C1] [M1] |
| Handwriting and multilingual | Gartner cites "200 languages (including handwriting)" as a market expectation | Depends on the engine (Textract: English handwriting, a few Latin languages); "no language detection" | partial | [C1] [M1] |
| PII detection / redaction | GDPR / HIPAA; must mask before LLM calls or human review | Anti-prompt-injection guardrails exist; no PII redaction step | missing | [V10] |
| Active learning (corrections improve the model or prompt) | Accuracy should rise with use without a project per vendor | "Save as test case" is manual, in Hub only; run-time corrections are not captured | missing | [V11] [V12] [V7] |
| Evaluation datasets and regression testing | Prove that a new prompt or model is not worse before publishing | Test cases + "Validate extraction" (per-field pass/fail, summary %). No precision/recall/F1, no CI hook | partial | [V5] [V7] [C1] |
| A/B or side-by-side model comparison | Pick the cheapest model that meets the bar; Forrester: different models per function | One model per template; you compare by hand across versions | missing | [M2] [V5] |
| Model / prompt governance and versioning | Audit which template version produced a value | Versions with JSON diff; publish to workspace/org. No approval step and no link from a run to a template version (unverified) | partial | [C1] [V2] |
| Run-time dashboard (runs, errors, STP rate, latency, tokens, cost per template) | Ops and finance need STP and cost per document | Per-call token/latency metadata only. The 8.10 "agentic control plane" covers AI agents, not the IDP connector | missing | [C4] [V7] [M2] |
| Exception queue for failed / low-quality documents | Nothing should be silently dropped | BPMN incidents + user tasks, modeled by hand | partial | [V7] [V11] |
| Data residency / on-prem models | Regulated buyers cannot send documents to public LLMs | OpenAI-compatible endpoint allows self-hosted LLMs; Fast extract is local. OCR of scans still needs a cloud engine or ABBYY | partial | [C1] [C9] |
| Per-team / per-project LLM credentials and quotas | Chargeback, blast radius, separate keys per business unit | Platform-wide env vars in the connectors container (one key for everyone) unless cluster secrets are used; the Hub template uses legacy `{{secrets.X}}` | partial | [C4] |
| Reliable design-time extraction | Builders lose trust if the Hub hangs | Hub extraction can hang on "Extracting..." after the user's token expires (observed, [ISSUE-001](../issues/ISSUE-001-hub-idp-extracting-stuck-token-expiry.md)) | missing (bug) | observed |

### 2.2 RPA

| Feature | Why enterprises need it | What Camunda 8.10 has today | Gap | Evidence |
|---|---|---|---|---|
| Bot / worker fleet dashboard (online, busy, version, tags, last error) | Ops must see capacity and broken machines before SLAs slip | None in Hub/Operate; docs say to watch health and disk yourself | missing | [C6] [V18] |
| Work queues with SLA, priority, item status | Classic RPA operating model (queue items, SLA prediction, queue triggers) | Zeebe jobs per worker label + BPMN retries; no queue-item UI or SLA view | partial | [V14] [C6] |
| Scheduling | Nightly and periodic batches | BPMN timer start events cover it; no bot-level scheduler (not needed) | partial | [V14] |
| Attended bots (user starts a bot on their own desktop, e.g. from Tasklist) | Front-office work; the bot runs in the user's session | Not documented | missing (unverified) | [V18] [V19] |
| Credential vault (CyberArk, HashiCorp Vault, Azure KV, AWS SM) | Bots log into SAP, mainframes and portals; security teams require a vault | SaaS: connector secrets. Self-managed: env vars on the worker. 8.10 adds centralized secret resolution for AWS/GCP secret managers, but "no HashiCorp Vault or Azure Key Vault yet" | announced / partial | [C4] [C6] [V13] |
| Run artifacts (screenshots, video, Robot log, Playwright trace) attached to the run | Fast root cause on unattended failures | The worker produces execution reports via read-only artifact URLs on the worker; not surfaced in Operate. Browser library can record video and traces | partial | [C6] [V18] [V22] |
| Recorder (record clicks into a script) | Lowers the skill bar for citizen developers | None in Hub; a community `robotframework-browser-recorder` exists | missing | [V21] |
| Self-healing selectors | UI changes are the main cause of bot breakage | None | missing | [V15] |
| Test run / debug from Hub | Fast inner loop for script authors | Sandbox local test needs a connected worker; no button in self-managed Hub without one (observed) | partial | [C5] [C6] |
| Worker image ready for browsers | Most bots drive web apps | Upstream `rpa-worker` image ships no browser (observed); users build their own | missing | observed |
| Autoscaling workers / managed bot pools | Peak loads (month end) | Docs: one worker per VM, provision more from a VM template manually | partial | [C6] [V19] |
| Citrix / VDI / mainframe terminal | Many legacy apps only exist behind Citrix or 3270 | rpaframework Windows/Desktop libraries (image-based); no Citrix virtual-channel runtime found | unverified | [V17] [C5] |
| Script isolation | Scripts run with the worker's OS permissions | "Sandbox does not isolate scripts from the host" | missing | [C5] [C6] |
| Self-managed parity (connector template, secrets backend) | Regulated buyers run self-managed | RPA connector template must be uploaded and published by hand; secrets backend is SaaS-only (observed) | partial | [C6] |
| Licensing / metering per bot | Buyers budget RPA per bot or per run | Not researched for Camunda | unverified | [V19] |
| Migration from UiPath / Blue Prism / AA | Buyers consolidate vendors; RPA estates are large | No converter; market tools target Power Automate / ServiceNow, with heavy manual rework | missing | [V20] |
| Agentic RPA: AI agent uses bots or computer-use models as tools | 2025-26 trend; computer use as a fallback where selectors fail | AI Agent + ad-hoc sub-process can probably call an RPA task as a tool (unverified); no computer-use model integration | partial (unverified) | [V16] [M4] |

### 2.3 Cross-cutting

| Feature | Why enterprises need it | What Camunda 8.10 has today | Gap | Evidence |
|---|---|---|---|---|
| One operations view for IDP + RPA + agents (volume, STP, failures, cost) | One automation CoE dashboard instead of three | 8.10 agentic control plane in Optimize (agents only); Operate per instance | partial / announced (agents) | [C4] |
| Documents visible on the process instance | Reviewers and auditors open the actual file | 8.10: Operate lists attached documents with previews; S3-compatible stores and IRSA supported. But documents uploaded by RPA scripts are not recognised ([ISSUE-002](../issues/ISSUE-002-operate-ignores-rpa-document-references.md)) | partial (bug) | [C4] |
| Durable document storage by default | In-memory store loses evidence | Default in-memory; S3/GCS/Azure/MinIO configurable | none (config) | [C4] |
| Testing automation in CI | Regression tests for non-deterministic steps | 8.10 Camunda Process Test adds judge / semantic assertions for agents; not wired to IDP test cases | partial | [C4] |
| Reviewer task UX in chat tools | Reviewers live in Teams / Slack | 8.10 Slack and Teams task actions | none (8.10) | [C4] |
| Secrets in external vaults for all runtimes | One policy for connectors, IDP and RPA | 8.10 centralized resolution (AWS/GCP), no HashiCorp/Azure yet | announced / partial | [C4] |

## 3. Top 8 to build first

Ranked by customer value divided by effort for a small pod (2-4 engineers, about 1 quarter per item or less).
Each slice reuses existing Camunda parts (element templates, Tasklist forms, Operate document preview, Optimize).

1. **Confidence-gated review task for IDP.** This is the feature every IDP vendor and analyst puts at the centre
   [M2][V1][V7]. Camunda already has user tasks, forms and (in 8.10) document previews, so the missing piece is glue.
   *MVP:* a threshold per field in the template; the connector returns `needsReview` + `reviewReasons`; a ready-made
   "IDP review" form and sub-process template show the document next to the fields and write the corrections back.
2. **Typed fields + validation rules in the extraction template.** UiPath's own docs say business rules beat
   confidence [V1]. This also gives unstructured (LLM) extraction a cheap "not sure" signal it lacks today. *MVP:* field type
   (string, number, date, enum, regex), required flag, normalization (ISO dates, decimals); a failed check sets
   `needsReview`. Runs inside the connector, so there are no new services.
3. **Source grounding per field (page + text span, bounding box where the engine provides it).** The review task in
   (1) is slow without it, and auditors ask for it [V2][V8]. *MVP:* ask the LLM to return page number + verbatim quote
   per field, verify the quote exists in the extracted text, and highlight it in the review form. Bounding boxes from
   Textract / Azure DI come in a second slice.
4. **IDP runtime metrics (runs, error rate, STP rate, tokens, estimated cost per template version).** Buyers justify
   IDP on cost per page and STP [M2][V7]. 8.10 already has an agent control plane to copy. *MVP:* the connector emits
   Prometheus metrics tagged by template id/version and model; one Optimize/Grafana dashboard; a cost table per
   model, configured by the admin.
5. **RPA run artifacts in Operate.** Unattended failures are where RPA cost goes; Microsoft ships screenshots and
   60-second video logs for this [V18]. *MVP:* on failure (or always, by a flag) the worker uploads `log.html`, the
   last screenshot and an optional Playwright trace as Camunda documents and links them in the incident / variables.
   This reuses the 8.10 document preview in Operate.
6. **Corrections become test cases + side-by-side model comparison.** This closes the loop that AA, Hyperscience and AWS
   sell as "learning" [V11][V12][V7] without training models. *MVP:* a reviewer correction from (1) can be promoted
   to a test case in the Hub project; "Validate extraction" can run two models or versions on the same set and show
   per-field accuracy, tokens and latency.
7. **External credential vault for the RPA worker (HashiCorp Vault first, then CyberArk).** This is a hard security
   gate in banks and insurers, and UiPath lists both as standard [V13]. 8.10 has started centralized secret resolution
   but not for Vault [C4]. *MVP:* a secret-provider SPI in the worker with a Vault KV implementation; `${secrets.X}`
   resolves the same way in SaaS and self-managed.
8. **RPA worker fleet view.** Without it, ops cannot tell "no jobs" from "all bots dead" [V18][C6]. *MVP:* workers
   send a heartbeat (id, tags, version, busy/idle, last error), plus a simple list in Hub or Operate with a
   stale-worker alert. Also ship a worker image variant with Chromium/Playwright preinstalled (observed gap).

Next in line (higher effort or less certain value): document splitting [V3][V5], PII redaction before LLM / review
[V10], computer-use fallback as an agent tool [V16][M4], self-healing selectors [V15], attended bots, migration
tooling [V20].

## 4. Sources

Camunda
- [C1] IDP reference (8.10/8.11 docs): https://docs.camunda.io/docs/next/components/hub/workspace/modeler/idp/idp-reference/
- [C2] IDP structured extraction (confidence scores): https://docs.camunda.io/docs/components/modeler/web-modeler/idp/idp-structured-extraction/
- [C3] IDP example (user task + extraction): https://docs.camunda.io/docs/components/modeler/web-modeler/idp/idp-example/
- [C4] Camunda 8.10 release notes: https://docs.camunda.io/docs/next/reference/announcements-release-notes/8100/8100-release-notes/
- [C5] RPA overview: https://docs.camunda.io/docs/next/components/rpa/overview
- [C6] RPA production setup: https://docs.camunda.io/docs/components/rpa/production/
- [C7] RPA product roadmap (JS page, contents not readable by our tools): https://roadmap.camunda.com/c/212-rpa-1-0
- [C8] Camunda x ABBYY, Dec 2025: https://camunda.com/blog/2025/12/abbyy-and-camunda-reliable-document-ai-for-agentic-processes/
- [C9] Camunda 8.7 IDP preview ("bring your own model" on roadmap): https://camunda.com/blog/2025/03/camunda-8-7-preview-intelligent-document-processing/
- [C10] Camunda IDP product page: https://camunda.com/platform/intelligent-document-processing/

Analysts
- [M1] Gartner MQ for IDP 2025 (abstract): https://www.gartner.com/en/documents/6912666 · Critical Capabilities (abstract): https://www.gartner.com/en/documents/6923566 · public copy via ABBYY: https://www.abbyy.com/-/jssmedia/project/abbyy/abbyy/insights/resource-center/pdfs/Magic-Quadrant-for-IDP-2025.pdf
- [M2] Forrester, Findings from the Wave: Document Mining and Analytics Platforms Q2 2026: https://www.forrester.com/blogs/findings-from-the-forrester-wave-document-mining-and-analytics-platforms-q2-2026/
- [M3] Forrester, AI changes the IDP market (Nov 2025): https://www.forrester.com/blogs/ai-changes-the-intelligent-document-processing-idp-market/
- [M4] Gartner view on AI agents vs RPA (secondary coverage): https://atmarkit.itmedia.co.jp/ait/articles/2601/16/news001.html · https://www.itpro.com/technology/artificial-intelligence/agentic-ai-tools-gartner-agent-washing

Vendors (IDP)
- [V1] UiPath DU, confidence and Validation Station: https://docs.uipath.com/document-understanding/automation-cloud/latest/classic-user-guide/training-high-performing-models
- [V2] UiPath IXP (field-level attribution): https://www.uipath.com/product/ixp · https://docs.uipath.com/ixp/automation-cloud/latest/release-notes/ucd-september-2025
- [V3] UiPath trainable splitter: https://docs.uipath.com/document-understanding/automation-cloud/latest/user-guide/trainable-splitter
- [V4] Rossum document splitting: https://knowledge-base.rossum.ai/docs/splitting-documents-in-rossum
- [V5] Google Document AI custom splitter / evaluation: https://docs.cloud.google.com/document-ai/docs/custom-splitter · https://docs.cloud.google.com/document-ai/docs/evaluate
- [V6] AWS A2I with Textract (confidence-triggered review): https://docs.aws.amazon.com/sagemaker/latest/dg/a2i-textract-task-type.html
- [V7] AWS GenAI IDP Accelerator, human review (thresholds, bbox, evaluation, cost): https://aws-solutions-library-samples.github.io/accelerated-intelligent-document-processing-on-aws/human-review
- [V8] Azure Document Intelligence layout (polygons, confidence): https://learn.microsoft.com/azure/ai-services/document-intelligence/concept-layout
- [V9] Azure Content Understanding, confidence and analyzer improvement: https://learn.microsoft.com/en-us/azure/ai-services/content-understanding/document/analyzer-improvement
- [V10] Azure AI Language document PII redaction: https://learn.microsoft.com/en-us/azure/ai-services/language-service/personally-identifiable-information/document-based-pii-overview
- [V11] Automation Anywhere validator and feedback: https://docs.automationanywhere.com/bundle/enterprise-v2019/page/idp-validate-documents.html · https://docs.automationanywhere.com/bundle/enterprise-v2019/page/idp-extraction.html
- [V12] Hyperscience on AWS (thresholds, review, feedback): https://aws.amazon.com/blogs/apn/how-hyperscience-modernizes-insurance-operations-with-intelligent-automation-on-aws
- [V23] Workato / MuleSoft IDP review thresholds: https://docs.workato.com/en/connectors/idp-by-workato · https://docs.mulesoft.com/idp/reviewing-processed-documents

Vendors (RPA)
- [V13] UiPath Orchestrator credential stores: https://docs.uipath.com/orchestrator/automation-cloud/latest/user-guide/about-credential-stores
- [V14] UiPath queue and time triggers, SLA: https://docs.uipath.com/orchestrator/automation-cloud/latest/user-guide/creating-a-queue-trigger · https://docs.uipath.com/orchestrator/automation-cloud/latest/USER-GUIDE/time-triggers
- [V15] UiPath Healing Agent: https://docs.uipath.com/agents/automation-cloud/latest/user-guide-ha/what-is-healing-agent
- [V16] UiPath ScreenPlay / Screen Agent: https://docs.uipath.com/agents/automation-cloud/latest/user-guide-screenplay/overview
- [V17] UiPath Citrix / Remote Runtime: https://docs.uipath.com/studio/standalone/latest/user-guide/about-automating-citrix-technologies
- [V18] Power Automate run monitoring, screenshots, video logs: https://learn.microsoft.com/power-automate/desktop-flows/monitor-desktop-flow-runs · https://learn.microsoft.com/en-us/troubleshoot/power-platform/power-automate/desktop-flows/troubleshoot-unattended-runs-with-screenshots · https://learn.microsoft.com/en-us/power-platform/release-plan/2026wave1/power-automate/video-logs-unattended-runs
- [V19] Power Automate hosted machine groups, licensing (attended vs unattended): https://learn.microsoft.com/power-automate/desktop-flows/hosted-machine-groups · https://learn.microsoft.com/en-us/power-platform/admin/power-automate-licensing/types
- [V20] RPA migration tooling: https://www.servicenow.com/docs/r/oZRGKGLbfcn968v3Ubchmw/30pqbPSs4BEXPftou7Ci1g · https://www.blueprintsys.com/solutions/rpa-migration
- [V21] robotframework-browser-recorder (community): https://pypi.org/project/robotframework-browser-recorder/0.5.0/
- [V22] Playwright tracing: https://playwright.dev/python/docs/api/class-tracing

Notes for the reviewer
- "observed" = seen in our self-managed 8.10 install, not in docs.
- I could not read roadmap.camunda.com (JS-rendered). Anything listed there may already be planned; check [C7] before
  pitching items 5, 7 and 8.
- Vendor accuracy and automation numbers are vendor claims; none are quoted here as facts.
