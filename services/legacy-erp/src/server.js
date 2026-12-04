// "ACME Finance 2003": a deliberately old-fashioned web ERP with no API, only HTML forms behind a
// login. It exists so the invoice process has something an RPA bot must click through.
// Business rules: an invoice number may be posted once per supplier; amounts above 50,000 need a
// second signature and are refused here. Zero dependencies, state in one JSON file.
import { createServer } from 'node:http';
import { readFileSync, writeFileSync, renameSync, mkdirSync } from 'node:fs';
import { dirname } from 'node:path';
import { randomBytes } from 'node:crypto';

const PORT = Number(process.env.PORT ?? 8080);
const USER = process.env.ERP_USER ?? 'clerk';
const PASSWORD = process.env.ERP_PASSWORD ?? process.env.LEGACY_ERP_PASSWORD;
const STATE = process.env.STATE_PATH ?? new URL('../state/erp.json', import.meta.url).pathname;
const SLOW_MS = Number(process.env.ERP_SLOW_MS ?? 400); // legacy systems are slow; bots must wait
if (!PASSWORD) throw new Error('ERP_PASSWORD (or LEGACY_ERP_PASSWORD) is required');

const sessions = new Set();
let db;
try { db = JSON.parse(readFileSync(STATE, 'utf8')); } catch { db = { seq: 0, invoices: [] }; }
const save = () => { mkdirSync(dirname(STATE), { recursive: true }); writeFileSync(STATE + '.tmp', JSON.stringify(db, null, 2)); renameSync(STATE + '.tmp', STATE); };

const esc = (s) => String(s ?? '').replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
const page = (title, body, user) => `<!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.01 Transitional//EN">
<html><head><title>ACME Finance 2003 - ${esc(title)}</title><meta charset="utf-8">
<style>
body{font-family:"Times New Roman",serif;background:#d4d0c8;margin:0}
#top{background:#000080;color:#fff;padding:4px 8px;font:bold 14px Tahoma,Arial}
#top span{float:right;font-weight:normal}
#nav{background:#ece9d8;border-bottom:2px groove #fff;padding:3px 8px;font:12px Tahoma}
#main{padding:12px}
table.grid{border-collapse:collapse;background:#fff;font:12px Tahoma}
table.grid td,table.grid th{border:1px solid #808080;padding:2px 6px}
table.grid th{background:#ece9d8}
fieldset{background:#ece9d8;font:12px Tahoma;width:420px}
.error{background:#ffffe1;border:1px solid #c00;color:#c00;padding:6px;font:bold 12px Tahoma;margin-bottom:8px}
.ok{background:#e1ffe1;border:1px solid #080;padding:6px;font:12px Tahoma}
</style></head><body>
<div id="top">ACME Finance 2003 &mdash; Accounts Payable ${user ? `<span>User: ${esc(user)} | <a style="color:#fff" href="/logout" id="logout">Log off</a></span>` : ''}</div>
${user ? '<div id="nav"><a href="/invoices" id="nav-invoices">Invoice register</a> | <a href="/invoices/new" id="new-invoice">Post new invoice</a></div>' : ''}
<div id="main">${body}</div></body></html>`;

const loginForm = (err) => page('Login', `${err ? `<div class="error" id="error">${esc(err)}</div>` : ''}
<form method="post" action="/login"><fieldset><legend>Sign on</legend>
<table><tr><td>User ID:</td><td><input name="username" id="username"></td></tr>
<tr><td>Password:</td><td><input name="password" id="password" type="password"></td></tr>
<tr><td></td><td><input type="submit" id="login" value="Sign on"></td></tr></table></fieldset></form>`);

const invoiceForm = (v = {}, err) => page('Post invoice', `${err ? `<div class="error" id="error">${esc(err)}</div>` : ''}
<form method="post" action="/invoices"><fieldset><legend>Post supplier invoice (screen AP-102)</legend><table>
<tr><td>Supplier:</td><td><input name="supplier" id="supplier" size="40" value="${esc(v.supplier)}"></td></tr>
<tr><td>Invoice No.:</td><td><input name="invoiceNumber" id="invoiceNumber" value="${esc(v.invoiceNumber)}"></td></tr>
<tr><td>PO No.:</td><td><input name="purchaseOrder" id="purchaseOrder" value="${esc(v.purchaseOrder)}"></td></tr>
<tr><td>Amount:</td><td><input name="amount" id="amount" value="${esc(v.amount)}"></td></tr>
<tr><td>Currency:</td><td><select name="currency" id="currency">${['USD', 'EUR', 'VND'].map((c) => `<option${v.currency === c ? ' selected' : ''}>${c}</option>`).join('')}</select></td></tr>
<tr><td></td><td><input type="submit" id="save" value="Post (F9)"></td></tr></table></fieldset></form>`, v.__user);

const parseForm = async (req) => {
  let body = '';
  for await (const chunk of req) body += chunk;
  return Object.fromEntries(new URLSearchParams(body));
};
const cookie = (req) => Object.fromEntries((req.headers.cookie ?? '').split(';').map((c) => c.trim().split('=')).filter((p) => p[0]));
const send = (res, status, html, headers = {}) => { res.writeHead(status, { 'content-type': 'text/html; charset=utf-8', ...headers }); res.end(html); };
const redirect = (res, to, headers = {}) => { res.writeHead(303, { location: to, ...headers }); res.end(); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x');
  if (url.pathname === '/health') return send(res, 200, 'ok');
  await sleep(SLOW_MS);
  const sid = cookie(req).ERPSESSION;
  const authed = sid && sessions.has(sid);

  if (url.pathname === '/login' && req.method === 'POST') {
    const f = await parseForm(req);
    if (f.username === USER && f.password === PASSWORD) {
      const s = randomBytes(16).toString('hex');
      sessions.add(s);
      return redirect(res, '/invoices', { 'set-cookie': `ERPSESSION=${s}; HttpOnly; Path=/` });
    }
    return send(res, 401, loginForm('Sign on failed: invalid user ID or password.'));
  }
  if (url.pathname === '/login' || !authed) return url.pathname === '/login' ? send(res, 200, loginForm()) : redirect(res, '/login');
  if (url.pathname === '/logout') { sessions.delete(sid); return redirect(res, '/login', { 'set-cookie': 'ERPSESSION=; Max-Age=0; Path=/' }); }

  if (url.pathname === '/invoices/new') return send(res, 200, invoiceForm({ __user: USER }));
  if (url.pathname === '/invoices' && req.method === 'POST') {
    const f = await parseForm(req);
    const amount = Number(String(f.amount).replace(/,/g, ''));
    const v = { ...f, __user: USER };
    if (!f.supplier || !f.invoiceNumber || !Number.isFinite(amount) || amount <= 0) return send(res, 422, invoiceForm(v, 'E-017 Mandatory field missing or amount invalid.'));
    const dup = db.invoices.find((i) => i.invoiceNumber === f.invoiceNumber && i.supplier === f.supplier);
    if (dup) return send(res, 409, invoiceForm(v, `E-042 Duplicate invoice: ${f.invoiceNumber} was already posted as ${dup.docNumber}.`));
    if (amount > 50000) return send(res, 422, invoiceForm(v, 'E-051 Amount above 50,000 requires a second signature (screen AP-115).'));
    const docNumber = `AP-2026-${String(++db.seq).padStart(5, '0')}`;
    db.invoices.push({ docNumber, supplier: f.supplier, invoiceNumber: f.invoiceNumber, purchaseOrder: f.purchaseOrder, amount, currency: f.currency, postedAt: new Date().toISOString(), postedBy: USER });
    save();
    return redirect(res, `/invoices/${docNumber}`);
  }
  const m = url.pathname.match(/^\/invoices\/(AP-\d{4}-\d{5})$/);
  if (m) {
    const i = db.invoices.find((x) => x.docNumber === m[1]);
    if (!i) return send(res, 404, page('Not found', '<div class="error">Document not found.</div>', USER));
    return send(res, 200, page(i.docNumber, `<div class="ok" id="posted">Document <b id="doc-number">${i.docNumber}</b> posted.</div><br>
<table class="grid"><tr><th>Supplier</th><td id="doc-supplier">${esc(i.supplier)}</td></tr><tr><th>Invoice No.</th><td>${esc(i.invoiceNumber)}</td></tr>
<tr><th>Amount</th><td id="doc-amount">${i.amount.toFixed(2)} ${esc(i.currency)}</td></tr><tr><th>Posted</th><td>${i.postedAt} by ${esc(i.postedBy)}</td></tr></table>`, USER));
  }
  if (url.pathname === '/invoices' || url.pathname === '/') {
    const rows = db.invoices.slice().reverse().map((i) => `<tr><td><a href="/invoices/${i.docNumber}">${i.docNumber}</a></td><td>${esc(i.supplier)}</td><td>${esc(i.invoiceNumber)}</td><td>${esc(i.purchaseOrder)}</td><td align="right">${i.amount.toFixed(2)}</td><td>${esc(i.currency)}</td><td>${i.postedAt.slice(0, 19).replace('T', ' ')}</td></tr>`).join('');
    return send(res, 200, page('Invoice register', `<b>Invoice register</b> (${db.invoices.length} documents)<br><br>
<table class="grid" id="register"><tr><th>Doc No.</th><th>Supplier</th><th>Invoice No.</th><th>PO</th><th>Amount</th><th>Cur</th><th>Posted</th></tr>${rows || '<tr><td colspan="7">No documents.</td></tr>'}</table>`, USER));
  }
  return send(res, 404, page('Not found', 'Page not found.', USER));
}).listen(PORT, () => console.log(`legacy-erp on :${PORT} user=${USER}`));
