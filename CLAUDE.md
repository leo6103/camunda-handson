# camunda-handson — working rules

**This is an experimental project.** Optimize for speed: reach the goal first, fix the rest later.

- Act, don't ask. Make reasonable calls on your own (versions, hostnames, ports, config shape) and note them in the commit message or README.
- Commit on your own whenever a step works (small, frequent commits on `main`). Deploy to the VPS on your own. No need to ask first.
- Prefer "running and rough" over "perfect and not running". Leave a `TODO:` where you cut a corner, then move on.
- Still ask before: deleting data volumes on the VPS that hold real work, touching Cloudflare/DNS records that are not `camunda*`, or anything that costs money.
- Never commit `.creds/`, `.env`, tokens or passwords. Secrets live in `.creds/` (gitignored).

## Language

- All docs, READMEs, code comments and commit messages: **English**.
- Chat with the owner: Vietnamese.

## Where things are

- Layout and what can be modified: `README.md`.
- VPS, Hetzner, Cloudflare tunnel, deploy: skill `.claude/skills/camunda-infra/SKILL.md`.
- Stack config: `platform/README.md`.
