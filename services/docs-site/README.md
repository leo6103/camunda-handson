# docs-site: camunda-docs.leo6103.com

Also served as camunda-pitch.leo6103.com (same container, second tunnel route). Canonical URL stays camunda-docs.

The public write-up, one page: `docs/index.md`. Docusaurus 3 (the tool behind docs.camunda.io), served by nginx.
Own name and look, no Camunda logo or branding.

## Write

- Text: edit `docs/index.md` (Markdown/MDX). Sections (`##`) become the table of contents on the right.
- Images: put them in `static/img/`, use `![alt](/img/name.jpg)`.
- Videos: short compressed mp4 in `static/video/`, use `<video controls muted src="/video/name.mp4"></video>`.
  For long videos, embed an unlisted YouTube/Loom iframe instead.
- Diagrams: a ```` ```mermaid ```` block (flowchart, sequenceDiagram, timeline…).
- `<!-- TODO(leo): ... -->` comments are not rendered.

```bash
cd services/docs-site && npm install && npx docusaurus start   # live preview at http://localhost:3000
scripts/redeploy.sh camunda-docs                               # build on the VPS and restart
```

## Who reads it

- `scripts/docs-visits.sh`: page views from the nginx log (country from Cloudflare's `CF-IPCountry`, referer,
  browser). No IP addresses are stored. The log is on the volume `camunda-docs-visits`, so it survives redeploys.
- Tag the links you send: `https://camunda-docs.leo6103.com/?ref=camunda-ta` shows up as `ref=camunda-ta`.
- Only the first page load reaches the server; clicks inside the page (table of contents) do not.
- Cloudflare Web Analytics is on for the whole zone `leo6103.com` (RUM setting `on`, automatic setup): Cloudflare
  injects its cookie-free beacon into every HTML page it proxies, so it also counts views the nginx log misses
  (JavaScript-side page loads, Core Web Vitals). Dashboard: Analytics & Logs → Web Analytics.
  `scripts/docs-visits.sh cf [days]` reads the same numbers through the GraphQL Analytics API (last 7 days at most;
  longer windows filtered by host come back empty).
