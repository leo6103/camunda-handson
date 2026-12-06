import { token } from './auth.js';

async function call(method, path, body, { raw = false } = {}) {
  const headers = { authorization: `Bearer ${await token()}` };
  let payload = body;
  if (body !== undefined && !(body instanceof FormData)) {
    headers['content-type'] = 'application/json';
    payload = JSON.stringify(body);
  }
  const res = await fetch(`/api${path}`, { method, headers, body: payload });
  if (!res.ok) {
    let message = `${res.status} ${res.statusText}`;
    try { message = (await res.json()).message ?? message; } catch { /* not JSON */ }
    throw new Error(message);
  }
  if (raw) return res;
  return res.status === 204 ? null : res.json();
}

export const api = {
  get: (p) => call('GET', p),
  post: (p, b) => call('POST', p, b),
  put: (p, b) => call('PUT', p, b),
  del: (p) => call('DELETE', p),
  blob: async (p) => (await call('GET', p, undefined, { raw: true })).blob(),
  upload: (p, file) => { const f = new FormData(); f.append('file', file); return call('POST', p, f); },
};

/** Saves a response as a file (template JSON, BPMN). */
export async function download(path, fileName) {
  const url = URL.createObjectURL(await api.blob(path));
  const a = Object.assign(document.createElement('a'), { href: url, download: fileName });
  a.click();
  URL.revokeObjectURL(url);
}
