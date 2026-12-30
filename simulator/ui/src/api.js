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

export async function request(path, { method = 'GET', body } = {}) {
  const t = token.get();
  const res = await fetch(path, {
    method,
    headers: {
      Accept: 'application/json',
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
    const id = data?.requestId || res.headers.get('X-Request-ID');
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
