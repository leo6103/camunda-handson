---
slug: /
title: Introduction & why I built this
displayed_sidebar: null
---

# Introduction & why I built this

Hi, I'm Leo, a full-stack software engineer from Vietnam with 4.5 years of building SaaS products at every stage:
from early ideas and proofs of concept, through launch, to mature products running under heavy traffic.

Last week I read the opening for a [**Product Builder in Camunda's IDP & RPA pod**](https://camunda.com/careers/all-jobs/?ashby_jid=63db73cf-9301-446a-8784-ace6dd30c1bf#jobs) and recognised the way I like to
work: go straight at the problem, make the call, and use modern AI tools to turn an idea into something that runs,
quickly, without lowering the engineering bar.

Before sending a standard application, I decided to try the product myself. In a few days I pulled the source
and the public Docker images, set up Camunda 8 Self-Managed on my own server, and built a mini-project that rebuilds
the IDP project: my own UI and backend, integrated directly with Camunda Hub and the orchestration core through their APIs, plus a few
small improvements that make extracting data from unstructured documents easier to trust and to work with.

This page sums up how I approached the system, the small improvements I tried, and the prototype I built. It all runs
live: [the prototype](https://camunda-leo-idp-hub.leo6103.com), [its dashboard](https://camunda-grafana.leo6103.com),
[the source](https://github.com/leo6103/camunda-handson).

## Try it yourself

Log in with **`guest` / `guest`**. The account is read-only: you can open every screen, but not change, extract or
publish anything.

| What | Where |
|---|---|
| Leo IDP Hub, the prototype | [camunda-leo-idp-hub.leo6103.com](https://camunda-leo-idp-hub.leo6103.com) |
| Camunda Hub (workspace *Order Operations*) | [camunda-hub.leo6103.com](https://camunda-hub.leo6103.com) |
| Operate and Tasklist | [Operate](https://camunda.leo6103.com/operate), [Tasklist](https://camunda.leo6103.com/tasklist) |
| Runtime dashboard (no login) | [camunda-grafana.leo6103.com](https://camunda-grafana.leo6103.com) |

## Camunda 8 in one picture

Three groups of containers: **Core** runs processes, **Connectors** do the work that leaves the engine, **Hub** is
where people design. Identity and Keycloak sit across all three.

```mermaid
flowchart LR
  user([People and systems])
  subgraph Hub["Hub (design)"]
    modeler[Web Modeler]
    idp[IDP projects]
    templates[(element templates)]
  end
  subgraph Core["Core (orchestration)"]
    api[REST /v2 + gRPC]
    engine[Zeebe engine]
    store[(secondary storage)]
    apps[Operate, Tasklist]
  end
  subgraph Conn["Connectors"]
    runtime[connector runtime]
  end
  llm[(LLM)]
  user --> modeler & apps
  idp -- publish --> templates
  templates -- applied to a service task --> modeler
  templates -. "same contract: job type, input variables, output" .- runtime
  modeler -- deploy the configured process --> api --> engine --> store
  apps --> store
  runtime -- activate / complete jobs --> api
  runtime --> llm
```

The idea that explains the rest: **the engine calls nothing**. A service task only creates a job; something outside
(a connector, an RPA bot, a helper inside Hub) activates it, does the work, and completes it.

Two things follow from it:

- **A connector is just a job worker, packaged.** It subscribes to one job type and turns a job's variables into a
  call to the outside world (an LLM, an API, a browser), then completes the job with the result.
- **An element template is what you set on a service task** to say which connector (which job type) handles it, and
  with what contract: the input variables it fills, the headers it sets, and the output the process gets back. The
  engine never reads the template; it only runs the service task the template configured.

## How I see Hub and its IDP project

From the outside, Hub is mostly a management layer around a few core pieces: **who may do what** (access and
identity), **element templates** and where they are shared, and the **Web Modeler** where processes are drawn and
deployed.

The IDP project follows the same idea. **What it produces is an element template**; publishing it is what makes the
extraction usable in a process. The connector that does the actual work is already written and packaged. Its core
logic is a call to an AI provider: an LLM for unstructured documents, or a document-AI service that returns every
value with its bounding box on the page for structured forms.

What the IDP project adds on top of producing a template is **the experience of building it**: add a field and its
prompt, run it on a sample document, see the value next to the document, keep the right value as a test case, then
validate every field against every test document at once. That design-and-test loop is the part I found most worth
rebuilding.

<figure>

![Hub's IDP project: Upload documents](/img/hub-idp-upload.jpg)

<figcaption>Hub's own IDP project, <i>Upload documents</i>: the sample documents to design and test with.</figcaption>
</figure>

<figure>

![Hub's IDP project: Extract data](/img/hub-idp-extract.jpg)

<figcaption><i>Extract data</i>: a field is a name and a prompt; the extracted value shows next to the expected one, with the document on the right.</figcaption>
</figure>

<figure>

![Hub's IDP project: Validate extraction](/img/hub-idp-validate.jpg)

<figcaption><i>Validate extraction</i>: every field over every test document, with the model and engine the published template will use.</figcaption>
</figure>

## How IDP works

An IDP project in Hub holds fields, prompts and sample documents. Publishing it creates an **element template**;
applied to a service task, it sets the job type, the fields and the model. At run time the IDP connector reads the
document, asks the LLM, and returns `extractedFields` to the process.

```mermaid
sequenceDiagram
  participant P as Process
  participant C as IDP connector
  participant L as LLM
  P->>C: job: document + fields (from the template)
  C->>L: prompt with the document text
  L-->>C: JSON answer
  C-->>P: extractedFields
```

Two things I found by tracing it:

- **The process gets values, nothing about how far to trust them.** No page, no quote, no certainty. A wrong total and
  a right one look the same to the next gateway. That is where my rebuild started.
- **Even a test extraction in Hub is a process instance.** Hub deploys a temporary process; a second job hands the
  result back to a worker inside Hub. That worker uses the clicking user's token and is recreated only every five
  minutes, so when the token expires first, *Extract* spins forever:

<video controls muted src="/video/issue-001-before-hub-extracting-stuck.mp4"></video>

## What I rebuilt

### The model behind an IDP project

Looking at how Hub stores an IDP project, the design comes down to three things: a project has **documents** and
**fields**, and a **test case is a document × a field**, the value that field should have in that document.
Validation runs every test case and records a result per document, field and model.

```mermaid
erDiagram
  PROJECT ||--o{ DOCUMENT : "sample documents"
  PROJECT ||--o{ FIELD : "name + prompt"
  DOCUMENT ||--o{ TEST_CASE : ""
  FIELD ||--o{ TEST_CASE : ""
  TEST_CASE {
    string expected_value "document x field"
  }
  TEST_CASE ||--o{ RESULT : "per model"
  PROJECT ||--o| TEMPLATE : "publish"
```

### The idea

With an AI agent helping me explore the system, I found that the final element template does not have to come from
Hub's own screens: any process can produce it, and Hub's public API accepts it and publishes it like its own. So the
whole design-and-test experience can be built anew, next to Hub, with a new frontend and backend that keep this model
and extend it:

```mermaid
erDiagram
  PROJECT ||--o{ DOCUMENT : ""
  PROJECT ||--o{ FIELD : "+ type, required, pattern, allowed values"
  DOCUMENT ||--o{ TEST_CASE : ""
  FIELD ||--o{ TEST_CASE : ""
  DOCUMENT ||--o{ RUN : "every extraction"
  RUN {
    string verdict "per field: OK, empty, needs review + why"
    string evidence "per field: page, quote, certainty"
    string review "the values a person settled on"
  }
  PROJECT ||--o{ TEMPLATE_VERSION : "published into Hub"
  TEMPLATE_VERSION ||--o{ PROCESS : "generated + deployed"
```

### The features I chose

The basics (fields, prompts, extract, validate, publish) already work well in Hub, so I kept them as they are and
picked what I missed when building a template:

- **Rules per field**: type, required, a pattern, allowed values. Checked after extraction, in the hub and in the
  process.
- **Evidence for every value**: the page, the quote it was read from, whether that quote is really in the document,
  and the model's certainty. Together they give a verdict per field: OK, empty, or *needs review* with the reason.
- **A review queue**: flagged and failed extractions wait for a person, who corrects the values next to the document;
  a correction can become the document's test case in one click.
- **Compare models**: the same test cases run with two to four models side by side, accuracy per field, tokens and
  time, to see what a cheaper model costs.
- **Publish straight into Camunda Hub**, to the workspace or the whole organization, so the template shows up in
  *Choose element template* without download or upload.
- **A process from a template**: a minimal one (extract, then *ready* or *needs a check*) is generated and deployed,
  ready for the next step.
- **Runs and runtime metrics**: every run with its tokens, time and instance; per template, failed runs,
  straight-through rate, tokens and cost on a dashboard.

### Hub and Leo IDP Hub side by side

The screens keep Hub's layout. What is new comes as tabs of their own (**Review**, **Runs**) or inside the existing
ones (rules, evidence, model comparison), never as a different layout.

<figure>

![Camunda Hub's IDP project tabs](/img/tabs-hub.png)

<figcaption>Camunda Hub: Upload documents, Extract data, Validate extraction.</figcaption>
</figure>

<figure>

![Leo IDP Hub tabs](/img/tabs-leo.png)

<figcaption>Leo IDP Hub: the same three, plus Review (with the number of documents waiting) and Runs.</figcaption>
</figure>

### How it plugs in

The green blocks are the ones I built; the rest is Camunda.

```mermaid
flowchart LR
  hub[leo-idp-hub<br/>design, validate, publish]
  chub[Camunda Hub]
  core[Orchestration<br/>engine, documents]
  conn[leo-idp-connector<br/>leo:idp-extract:1]
  llm[(OpenAI)]
  mon[Prometheus + Grafana]
  hub -- "publish templates<br/>Hub public API v2" --> chub
  hub -- "deploy, start, search<br/>REST v2" --> core
  core -- jobs --> conn
  conn --> llm
  mon -. scrape .-> hub
  mon -. scrape .-> conn
  classDef mine fill:#e8f5e9,stroke:#2e7d32,color:#1b5e20
  class hub,conn,mon mine
```

The extraction runs through my own connector (`leo:idp-extract:1`): the same inputs and output as Camunda's IDP
connector, plus the evidence for every value and error codes a process can branch on.

![Extract data in Leo IDP Hub](/img/extract.jpg)

![Validate extraction in Leo IDP Hub](/img/validate.jpg)

The demo is deliberately small: supplier invoices through a one-task process, and 14 test documents that each test
one thing (VAT, two pages, a scan, a photo, a wrong currency, a delivery note…). An RPA step into a legacy ERP is
ready to plug in after it.

## What I learned

- Even after a few days of customising one feature, I am still struck by the core idea of Camunda: one model of the
  process that business and developers both read, which keeps them on the same page however complex the work gets.
- There are many ideas here I will borrow. And I believe Camunda has a lot of room in the AI era, where deterministic
  workflows and non-deterministic, agentic ones have to work together.

## Limits and next steps

- I have not had much time to go deeper; the features above mostly need some polish.
- One idea I would like to try: combine the LLM's answer with a document-AI model that returns bounding boxes, so
  every field can be traced back to the exact spot on the page it came from.
- For RPA: I have used agentic flows with Playwright to test in the browser, and I believe there is a lot more to
  build on that side, given time.
