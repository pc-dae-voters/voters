// The chat panel, in the voters UI and the simulator UI: the signed in user asks questions about the register and the
// simulation in plain English, and voters-chat, /api/chat, streams Claude's answer, see go/internal/chat. It's only
// shown to users with READ in the chat scope, /api/auth/me's permissions' chat, and only when GET /api/chat/status
// says the chat is available, e.g. the cluster has its credential.
//
//   mountChat({ token, user, onSignedOut }) -> { destroy() }
//
// token is a function returning the user's voters-api token, user /api/auth/me's response, and onSignedOut is called
// when the chat's request is refused for the token, 401. The conversation is kept in the page, not stored, and sent
// with each question, up to MAX_TURNS earlier turns. Answers are shown as text, never as HTML.
(function (root) {
  'use strict';

  const MAX_TURNS = 20;
  const MAX_CHARS = 20000;
  const MAX_QUESTION = 2000;

  const canChat = user => Boolean(user?.permissions?.chat?.includes('READ'));

  function newRequestId() {
    if (root.crypto?.randomUUID) return root.crypto.randomUUID();
    return `${Date.now().toString(16)}-${Math.random().toString(16).slice(2)}`;
  }

  // The turns to send with a question: the latest, at most MAX_TURNS, and MAX_CHARS in all
  function recent(history) {
    const turns = history.slice(-MAX_TURNS);
    let size = turns.reduce((n, t) => n + t.text.length, 0);
    while (turns.length && size > MAX_CHARS) size -= turns.shift().text.length;
    return turns;
  }

  // Reads a response's server-sent events, calling onEvent(name, data) for each
  async function readEvents(res, onEvent) {
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    for (;;) {
      const { value, done } = await reader.read();
      buffer += decoder.decode(value || new Uint8Array(), { stream: !done });
      let end;
      while ((end = buffer.indexOf('\n\n')) >= 0) {
        const block = buffer.slice(0, end);
        buffer = buffer.slice(end + 2);
        let name = 'message';
        let data = '';
        for (const line of block.split('\n')) {
          if (line.startsWith('event: ')) name = line.slice(7);
          else if (line.startsWith('data: ')) data += line.slice(6);
        }
        let parsed = {};
        try { parsed = JSON.parse(data); } catch { /* not JSON */ }
        onEvent(name, parsed);
      }
      if (done) return;
    }
  }

  function el(doc, tag, className, text) {
    const e = doc.createElement(tag);
    if (className) e.className = className;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function mountChat({ token, user, onSignedOut = () => {}, fetch: fetchFn } = {}) {
    const doc = root.document;
    const doFetch = fetchFn || ((...args) => root.fetch(...args));
    let destroyed = false;
    let nodes = [];
    const none = { destroy() { destroyed = true; nodes.forEach(n => n.remove()); nodes = []; } };
    if (!canChat(user) || !token()) return none;

    doFetch('/api/chat/status', { headers: { Accept: 'application/json', 'X-Request-ID': newRequestId() } })
      .then(res => (res.ok ? res.json() : null))
      .then(status => { if (status?.available && !destroyed) build(); })
      .catch(() => { /* no chat service, no panel */ });

    function build() {
      let history = [];
      let busy = null;

      const button = el(doc, 'button', 'chat-toggle', 'Ask a question');
      button.type = 'button';
      button.setAttribute('aria-expanded', 'false');
      button.setAttribute('aria-controls', 'chat-panel');

      const panel = el(doc, 'section', 'chat-panel');
      panel.id = 'chat-panel';
      panel.hidden = true;
      panel.setAttribute('aria-label', 'Ask about the register');
      const head = el(doc, 'div', 'chat-head');
      head.append(el(doc, 'h2', '', 'Ask about the register'));
      const fresh = el(doc, 'button', 'chat-new', 'New conversation');
      fresh.type = 'button';
      const close = el(doc, 'button', 'chat-close', '×');
      close.type = 'button';
      close.setAttribute('aria-label', 'Close');
      head.append(fresh, close);
      const note = el(doc, 'p', 'chat-note muted',
        'Claude answers from what you can see in the register, and can be wrong. It can\'t change anything.');
      const log = el(doc, 'div', 'chat-log');
      log.setAttribute('aria-live', 'polite');
      const form = el(doc, 'form', 'chat-form');
      const input = el(doc, 'textarea');
      input.name = 'question';
      input.rows = 2;
      input.maxLength = MAX_QUESTION;
      input.placeholder = 'e.g. How many voters are there in Bristol West?';
      input.setAttribute('aria-label', 'Your question');
      const send = el(doc, 'button', 'primary', 'Ask');
      form.append(input, send);
      panel.append(head, note, log, form);
      doc.body.append(button, panel);
      nodes = [button, panel];

      const show = open => {
        panel.hidden = !open;
        button.setAttribute('aria-expanded', String(open));
        if (open) input.focus();
      };
      button.addEventListener('click', () => show(panel.hidden));
      close.addEventListener('click', () => show(false));
      fresh.addEventListener('click', () => {
        busy?.abort();
        history = [];
        log.replaceChildren();
        input.focus();
      });
      input.addEventListener('keydown', e => {
        if (e.key === 'Enter' && !e.shiftKey) {
          e.preventDefault();
          form.requestSubmit();
        }
      });

      form.addEventListener('submit', async e => {
        e.preventDefault();
        const question = input.value.trim();
        if (!question || busy) return;
        input.value = '';
        log.append(el(doc, 'div', 'chat-msg chat-user', question));
        const answer = el(doc, 'div', 'chat-msg chat-assistant');
        const status = el(doc, 'div', 'chat-status muted', 'Thinking…');
        log.append(answer, status);
        log.scrollTop = log.scrollHeight;
        const failed = message => {
          status.remove();
          answer.classList.add('chat-error');
          answer.textContent = message;
        };
        busy = new AbortController();
        send.disabled = true;
        try {
          const requestId = newRequestId();
          const res = await doFetch('/api/chat', {
            method: 'POST',
            signal: busy.signal,
            headers: { Accept: 'text/event-stream', 'Content-Type': 'application/json', 'X-Request-ID': requestId, Authorization: `Bearer ${token()}` },
            body: JSON.stringify({ question, history: recent(history) }),
          });
          if (!res.ok) {
            const body = await res.json().catch(() => null);
            if (res.status === 401) onSignedOut(body?.detail);
            failed(body?.detail || `${res.status} ${res.statusText}`);
            return;
          }
          let text = '';
          let ok = false;
          await readEvents(res, (name, data) => {
            if (name === 'delta') {
              text += data.text || '';
              answer.textContent = text;
              status.textContent = '';
            } else if (name === 'tool') {
              status.textContent = `Looking up ${String(data.name || '').replace(/_/g, ' ')}…`;
            } else if (name === 'done') {
              ok = true;
            } else if (name === 'error') {
              failed(data.requestId && data.reason === 'error' ? `${data.message} (request id ${data.requestId})` : data.message || 'The chat couldn\'t answer');
            }
            log.scrollTop = log.scrollHeight;
          });
          if (ok) {
            status.remove();
            history.push({ role: 'user', text: question }, { role: 'assistant', text });
          } else if (!answer.classList.contains('chat-error')) {
            failed('The answer stopped, try again');
          }
        } catch (err) {
          if (err?.name === 'AbortError') status.remove();
          else failed('The chat couldn\'t be reached, try again');
        } finally {
          busy = null;
          send.disabled = false;
        }
      });
    }

    return none;
  }

  root.mountChat = mountChat;
  if (typeof module !== 'undefined' && module.exports) module.exports = { mountChat, recent, canChat };
})(typeof window !== 'undefined' ? window : globalThis);
