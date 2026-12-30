// Calls sim-api, /api/simulator, and voters-api, /api, on the same host, with the token from signing in to
// voters-api. The voters UI keeps its token under the same key, so signing in to either signs in to both.
const TOKEN_KEY = 'voters-token';

export class SignedOut extends Error {}

export const token = {
  get: () => { try { return localStorage.getItem(TOKEN_KEY); } catch { return null; } },
  set: t => { try { localStorage.setItem(TOKEN_KEY, t); } catch { /* lasts until reload */ } },
  clear: () => { try { localStorage.removeItem(TOKEN_KEY); } catch { /* nothing stored */ } },
};

let onSignedOut = () => {};
export const whenSignedOut = f => { onSignedOut = f; };

// A new request id, sent as X-Request-ID with each call, see the README's Request, correlation and trace IDs. The
// server returns it, or one it made if this wasn't sent, in the response's X-Request-ID
export function newRequestId() {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID();
  const b = globalThis.crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = [...b].map(x => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

export async function request(path, { method = 'GET', body } = {}) {
  const t = token.get();
  const requestId = newRequestId();
  const res = await fetch(path, {
    method,
    headers: {
      Accept: 'application/json',
      'X-Request-ID': requestId,
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
      ...(t ? { Authorization: `Bearer ${t}` } : {}),
    },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (res.status === 204) return null;
  const data = await res.json().catch(() => null);
  if (res.status === 401 && path !== '/api/auth/login') {
    token.clear();
    onSignedOut(data?.detail);
    throw new SignedOut(data?.detail || 'Sign in again');
  }
  if (!res.ok) {
    // A server failure's message has its request id, so a user can quote it and its log lines and trace can be found
    const message = data?.detail || data?.message || `${res.status} ${res.statusText}`;
    const id = data?.requestId || res.headers.get('X-Request-ID') || requestId;
    const e = new Error(res.status >= 500 && id ? `${message} (request id ${id})` : message);
    e.status = res.status;
    e.requestId = id;
    throw e;
  }
  return data;
}

export const sim = (path, options) => request(`/api/simulator${path}`, options);

export const fmtNum = n => Number(n).toLocaleString('en-GB');
export const fmtDate = d => d ? new Date(String(d).slice(0, 10) + 'T00:00:00').toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : '';
export const fmtRate = rate => rate >= 1440 ? 'a day a minute' : rate >= 24 ? `${fmtNum(Math.round(rate / 24 * 10) / 10)} days an hour`.replace(/^1 days/, 'a day')
  : rate > 1 ? `${fmtNum(rate)}× real time` : 'real time';
