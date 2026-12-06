---
slug: /
title: Camunda, read top-down
displayed_sidebar: null
---

# Camunda, read top-down

I saw the **Product Builder, IDP & RPA** opening at Camunda and wanted to understand the product from the inside
before talking about it. So I spent a week on one question:

> How does a document become structured data inside a Camunda process, and where does it go wrong?

I ran the whole platform myself (Camunda 8.10 self-managed on a VPS), read how its blocks talk to each other, then
rebuilt the IDP project at a small scale with a few improvements where something felt missing. Everything below runs
live: [the hub](https://camunda-leo-idp-hub.leo6103.com), [the dashboard](https://camunda-grafana.leo6103.com),
[the source](https://github.com/leo6103/camunda-handson).

<!-- TODO(leo): adjust the wording to your own voice -->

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
  modeler -- deploy --> api --> engine --> store
  apps --> store
  runtime -- activate / complete jobs --> api
  runtime --> llm
```

The idea that explains the rest: **the engine calls nothing**. A service task only creates a job; something outside
(a connector, an RPA bot, a helper inside Hub) activates it, does the work, and completes it.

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

```mermaid
flowchart LR
  subgraph mine["Built in this project"]
    hub[leo-idp-hub<br/>design, validate, publish]
    conn[leo-idp-connector<br/>leo:idp-extract:1]
    mon[Prometheus + Grafana]
  end
  chub[Camunda Hub]
  core[Orchestration]
  llm[(OpenAI)]
  hub -- publish templates, API v2 --> chub
  hub -- deploy, start, search --> core
  core -- jobs --> conn --> llm
  mon -. scrape .-> conn & hub
```

- **leo-idp-connector**: same inputs and output as Camunda's IDP connector, plus for every value the page, the quote,
  whether that quote really is in the document, and the model's certainty. Failures come with codes a process can
  branch on.
- **leo-idp-hub**: the IDP project screens laid out like Hub's (upload, extract, validate, publish), plus rules per
  field, a verdict per value, a review queue, model comparison, and publishing straight into Camunda Hub so the
  template shows up in *Choose element template*.
- **Metrics per template**: failed runs, straight-through rate, tokens and cost, each checked against what the engine
  recorded for the same instances.

![Extract data](/img/extract.jpg)

![Validate extraction](/img/validate.jpg)

The demo is deliberately small: supplier invoices through a one-task process (extract, then *ready* or *needs a
check*), and 14 test documents that each test one thing (VAT, two pages, a scan, a photo, a wrong currency, a
delivery note…). An RPA step into a legacy ERP is ready to plug in after it.

## What I learned

- **Hub's permissions do not come from Keycloak.** A token with the right audience still got `403` from the public API:
  Hub asks Management Identity for each token's permissions.
- **Telling the model a rule made it hide the evidence.** "Allowed: USD, EUR, VND; otherwise null" turned a JPY invoice
  into an empty field. Rules are now hints, and the check after extraction flags the real value.
- **A metric that never counted the first event.** Prometheus' `increase()` misses the first value of a new series, so
  the dashboard showed 1.457 runs instead of 6 and the failure alert never fired. Found by an end-to-end check.

## Limits and next steps

- Certainty is the model's token probability, not a calibrated accuracy; 14 invented documents show behaviour, not
  real-world accuracy. Next: calibrate per field on a labelled set.
- The strongest trust signal is a cross-check with a system of record (PO amount, supplier master). Not built yet.
- Reviewed production documents should flow back as test cases, pushed by the runtime rather than pulled.
