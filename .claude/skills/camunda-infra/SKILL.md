---
name: camunda-infra
description: Operate the infrastructure of the camunda-handson project - SSH into the Hetzner VPS (leo-hetzner-vps-01), recover it through hcloud rescue, manage the Cloudflare tunnel camunda-hetzner (routes, DNS on leo6103.com), and deploy the platform/ stack. Use for any task that touches the VPS, Docker on the VPS, Cloudflare tunnel/DNS/Access, or a deploy.
---

# camunda-infra

Everything below works without passwords or passphrases. Never print the contents of `.creds/` files;
read values with `set -a; . <file>; set +a` and pass them on.

## Where things are

| Thing | How to reach it |
|---|---|
| VPS | `ssh leo-hetzner-vps-01` (root@<vps-ip>, Hetzner cpx32: x86_64, 4 vCPU, 7.6 GB RAM, Ubuntu 24.04, Docker + Compose installed). `<vps-ip>` is kept out of this public repo: get it with `hcloud server ip vps01` or `ssh -G leo-hetzner-vps-01 \| awk '/^hostname /{print $2}'`. Key `~/.ssh/leo-hetzner-vps-01` has no passphrase. Password login is off (`/etc/ssh/sshd_config.d/00-keys-only.conf`). |
| Hetzner API | `hcloud` CLI, context `leo` (token stored by hcloud, not in `.creds`). Server name `vps01`. |
| Cloudflare account token | `.creds/.env.cloudflare.leo6103`: `TOKEN`, `ZONE_ID` (leo6103.com), `ACCOUNT_ID`. User token; can create/edit/delete tunnels, edit DNS, read/edit Access. |
| Tunnel | `.creds/.env.tunnel.camunda-hetzner`: `TUNNEL_NAME`, `TUNNEL_ID`, `TUNNEL_TOKEN` (what cloudflared runs with), `TUNNEL_HOSTNAMES`. Remotely managed: routes live in Cloudflare, not in a config file. |
| Platform secrets | `.creds/.env.platform`: Keycloak admin, DB passwords, OIDC client secrets, `DEMO_USER_PASSWORD` (login user `leo`). |
| Cloudflare Access | Since 2026-12-06 **no camunda-* host is behind Access** (removed on purpose: outsiders can open the demo; each app has its own login, Grafana is anonymous read-only). `cf.sh protect` puts it back. The service token `camunda-agent` (`.creds/.env.cf-access.camunda-agent`) still exists; scripts still send it, harmlessly. Other apps in that Access org belong to other projects: do not touch. |

## Cloudflare: use the helper

`.claude/skills/camunda-infra/cf.sh` (run from anywhere):

```bash
.claude/skills/camunda-infra/cf.sh status                                  # is cloudflared connected, from which IP
.claude/skills/camunda-infra/cf.sh routes                                  # hostname -> service
.claude/skills/camunda-infra/cf.sh route camunda-x.leo6103.com http://svc:8080   # add route + CNAME
.claude/skills/camunda-infra/cf.sh unroute camunda-x.leo6103.com
.claude/skills/camunda-infra/cf.sh access                                  # Access apps, tokens, login methods
.claude/skills/camunda-infra/cf.sh protect camunda-x.leo6103.com "$OWNER_EMAIL"   # put Access in front (email OTP for the owner)
```

Reaching an Access-protected hostname from a script:

```bash
set -a; . .creds/.env.cf-access.camunda-agent; set +a
curl -H "CF-Access-Client-Id: $CF_ACCESS_CLIENT_ID" -H "CF-Access-Client-Secret: $CF_ACCESS_CLIENT_SECRET" https://camunda-hub.leo6103.com/
```

Rules:
- Route targets are **compose service names** (`http://hub:8081`), because cloudflared runs as a
  container on the same Docker networks (`platform/docker-compose.tunnel.yaml`).
- Keep the `camunda-*` prefix for new hostnames; other subdomains in the zone belong to other projects.
  Never change records you did not create.
- `status` shows the connector origin IP. It must be `<vps-ip>`. Any other IP means someone else
  runs our tunnel token: report it to the user before acting.
- HTTP 530 on a hostname = route exists but no connector is running.

## VPS: common tasks

```bash
ssh leo-hetzner-vps-01 'docker ps --format "table {{.Names}}\t{{.Status}}"; free -h | head -2'
ssh leo-hetzner-vps-01 'cd /opt/camunda && docker compose -f docker-compose.vps.yaml logs --tail 100 <service>'
```

Deploy: `scripts/deploy.sh` syncs `platform/` to `/opt/camunda` and runs `docker compose -f docker-compose.vps.yaml up -d`.
`.env` on the VPS = `platform/.env.example` + `.creds/.env.platform` + tunnel token. Details and gotchas: `platform/README.md`.
Compose commands on the VPS: `cd /opt/camunda && docker compose -f docker-compose.vps.yaml ...`.

## If every hostname gives 530 and SSH times out

The VPS is up (`hcloud server describe vps01` says running, CPU metrics move) but its network is gone: seen on
2026-12-08, inbound packets dropped to 0 at 10:47 UTC with nothing in the kernel log. A soft reboot fixed it; every
container comes back on its own (restart policies) and the tunnel reconnects in ~1 min.

```bash
hcloud server metrics vps01 --type network --start <utc> --end <utc> -o json   # network.0.pps.in near 0 = no network
hcloud server reboot vps01        # ACPI reboot, ~2-3 min until SSH answers
```

## If SSH by key stops working

Do not ask for or use passwords. Recover through rescue with the key:

```bash
hcloud server enable-rescue --type linux64 --ssh-key leo-hetzner-vps-01 vps01
hcloud server reset vps01           # hard reset: confirm with the user first
# wait ~30s, then (rescue has its own host key):
ssh -o UserKnownHostsFile=/dev/null -o StrictHostKeyChecking=no -i ~/.ssh/leo-hetzner-vps-01 root@<vps-ip>
mount /dev/sda1 /mnt   # Ubuntu root; fix /mnt/root/.ssh/authorized_keys, then: umount /mnt && reboot
ssh-keygen -R <vps-ip>           # Ubuntu host key comes back after the reboot
```

## Building our own images from upstream/

Sources are in `upstream/` (gitignored), pinned in `scripts/upstream.lock`, cloned by
`scripts/fetch-upstream.sh`. Our commits live on branch `leo/<tag>` in each clone; run
`scripts/export-patches.sh` after committing so they are saved under `patches/` in this repo.

The VPS is x86_64 and the Mac is arm64: build the jar on the Mac, then
`docker buildx build --platform linux/amd64 -t <name>:leo-<tag> --load .`, and ship with
`docker save <image> | ssh leo-hetzner-vps-01 docker load` (no registry needed).
