// Tests of the chat panel, js/chat.js, in jsdom, against a stub of voters-chat's API: it's shown only to users with the
// chat and only when the chat is available, streams the answer as text, sends the conversation with the next
// question, and shows errors. And that the voters UI, app.js, mounts it for such a user
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { JSDOM, VirtualConsole } = require('jsdom');

const STATIC = path.join(__dirname, '../../voters-api/src/main/resources/static');
const wait = (ms = 0) => new Promise(resolve => setTimeout(resolve, ms));
const CHAT_USER = { username: 'reader', name: 'Reader', context: {}, permissions: { chat: ['READ'], citizens: ['READ'] } };

// A streamed response whose body is the server-sent events given, in chunks split mid-event, as a network may
function streamed(events) {
  const text = events.map(([name, data]) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`).join('');
  const bytes = new TextEncoder().encode(text);
  const chunks = [];
  for (let i = 0; i < bytes.length; i += 7) chunks.push(bytes.slice(i, i + 7));
  return {
    ok: true, status: 200,
    body: { getReader: () => ({ read: async () => (chunks.length ? { value: chunks.shift(), done: false } : { value: undefined, done: true }) }) },
  };
}

const json = (status, body) => ({ ok: status < 300, status, statusText: String(status), json: async () => body });

const windows = [];
test.afterEach(() => { windows.splice(0).forEach(w => w.close()); });

// A page with chat.js, whose fetch answers from routes: a function of the request returning a response
function page(routes) {
  const dom = new JSDOM('<!doctype html><html><body></body></html>', { url: 'https://voters.test/', runScripts: 'outside-only', pretendToBeVisual: true });
  windows.push(dom.window);
  dom.window.TextDecoder = TextDecoder;
  const requests = [];
  dom.window.fetch = async (url, options = {}) => {
    requests.push({ url, method: options.method || 'GET', headers: options.headers || {}, body: options.body ? JSON.parse(options.body) : undefined });
    const route = routes[`${options.method || 'GET'} ${url}`];
    return route ? route(requests.at(-1)) : json(404, { detail: 'Not found' });
  };
  dom.window.eval(fs.readFileSync(path.join(STATIC, 'js', 'chat.js'), 'utf8'));
  return { dom, doc: dom.window.document, requests };
}

async function ask(t, question) {
  const form = t.doc.querySelector('.chat-form');
  form.querySelector('textarea').value = question;
  form.dispatchEvent(new t.dom.window.Event('submit', { cancelable: true }));
  await wait(30);
}

test('the panel is only shown to users with the chat, when the chat is available', async () => {
  const available = () => json(200, { available: true });
  let t = page({ 'GET /api/chat/status': available });
  t.dom.window.mountChat({ token: () => 'test-token', user: { username: 'clerk', permissions: { citizens: ['READ'] } } });
  await wait(20);
  assert.equal(t.doc.querySelector('.chat-toggle'), null, 'no panel for a user without the chat');
  assert.equal(t.requests.length, 0, 'nor a request to the chat service');

  t = page({ 'GET /api/chat/status': () => json(200, { available: false, reason: 'not_configured' }) });
  t.dom.window.mountChat({ token: () => 'test-token', user: CHAT_USER });
  await wait(20);
  assert.equal(t.doc.querySelector('.chat-toggle'), null, 'no panel when the chat is unavailable');

  t = page({});
  t.dom.window.mountChat({ token: () => 'test-token', user: CHAT_USER });
  await wait(20);
  assert.equal(t.doc.querySelector('.chat-toggle'), null, 'no panel when there is no chat service');

  t = page({ 'GET /api/chat/status': available });
  const chat = t.dom.window.mountChat({ token: () => 'test-token', user: CHAT_USER });
  await wait(20);
  const toggle = t.doc.querySelector('.chat-toggle');
  assert.ok(toggle, 'the panel for a user with the chat');
  assert.equal(t.doc.querySelector('.chat-panel').hidden, true);
  toggle.click();
  assert.equal(t.doc.querySelector('.chat-panel').hidden, false, 'the button opens it');
  chat.destroy();
  assert.equal(t.doc.querySelector('.chat-toggle'), null, 'destroy removes it, e.g. on signing out');
});

test('an answer streams in as text, and the conversation is sent with the next question', async () => {
  const t = page({
    'GET /api/chat/status': () => json(200, { available: true }),
    'POST /api/chat': () => streamed([['tool', { name: 'find_citizen' }], ['delta', { text: 'There are ' }],
      ['delta', { text: '<b>42</b> citizens.' }], ['done', { outcome: 'ok' }]]),
  });
  t.dom.window.mountChat({ token: () => 'test-token', user: CHAT_USER });
  await wait(20);
  await ask(t, 'How many citizens?');
  const post = t.requests.find(r => r.method === 'POST');
  assert.equal(post.headers.Authorization, 'Bearer test-token', 'the user\'s token is sent');
  assert.ok(post.headers['X-Request-ID'], 'with a request id');
  assert.deepEqual(post.body, { question: 'How many citizens?', history: [] });
  const answer = t.doc.querySelector('.chat-assistant');
  assert.equal(answer.textContent, 'There are <b>42</b> citizens.', 'the answer is shown as text');
  assert.equal(answer.querySelector('b'), null, 'never as HTML');
  assert.equal(t.doc.querySelector('.chat-status'), null, 'the status goes when the answer is done');

  await ask(t, 'And in Bristol?');
  const second = t.requests.filter(r => r.method === 'POST')[1];
  assert.deepEqual(second.body.history, [{ role: 'user', text: 'How many citizens?' }, { role: 'assistant', text: 'There are <b>42</b> citizens.' }]);

  t.doc.querySelector('.chat-new').click();
  assert.equal(t.doc.querySelector('.chat-log').children.length, 0, 'a new conversation clears it');
  await ask(t, 'Hello');
  assert.deepEqual(t.requests.filter(r => r.method === 'POST')[2].body.history, [], 'and sends no earlier turns');
});

test('errors are shown, and a refused token signs the user out', async () => {
  let reply = () => streamed([['delta', { text: 'Partly' }], ['error', { reason: 'tool_limit', message: 'That question needed more than 12 lookups' }]]);
  const t = page({ 'GET /api/chat/status': () => json(200, { available: true }), 'POST /api/chat': () => reply() });
  let signedOut = null;
  t.dom.window.mountChat({ token: () => 'test-token', user: CHAT_USER, onSignedOut: detail => { signedOut = detail; } });
  await wait(20);
  await ask(t, 'Everything about everyone');
  let answers = t.doc.querySelectorAll('.chat-assistant');
  assert.equal(answers[0].textContent, 'That question needed more than 12 lookups');
  assert.ok(answers[0].classList.contains('chat-error'));

  reply = () => streamed([['error', { reason: 'error', message: 'The chat couldn\'t answer, try again', requestId: 'req-1' }]]);
  await ask(t, 'Again');
  answers = t.doc.querySelectorAll('.chat-assistant');
  assert.match(answers[1].textContent, /request id req-1/, 'a failure shows its request id');

  reply = () => json(429, { reason: 'rate_limited', detail: 'You\'ve asked 20 questions in the last hour' });
  await ask(t, 'More');
  assert.match(t.doc.querySelectorAll('.chat-assistant')[2].textContent, /20 questions/);

  reply = () => json(401, { detail: 'Sign in again' });
  await ask(t, 'More');
  assert.equal(signedOut, 'Sign in again');
});

test('only the latest turns are sent', () => {
  const dom = new JSDOM('', { runScripts: 'outside-only' });
  windows.push(dom.window);
  const chat = require('../../voters-api/src/main/resources/static/js/chat.js');
  const turns = Array.from({ length: 30 }, (_, i) => ({ role: i % 2 ? 'assistant' : 'user', text: `turn ${i}` }));
  assert.equal(chat.recent(turns).length, 20);
  assert.equal(chat.recent(turns)[0].text, 'turn 10');
  const big = [{ role: 'user', text: 'x'.repeat(15000) }, { role: 'assistant', text: 'y'.repeat(15000) }];
  assert.deepEqual(chat.recent(big).map(t => t.role), ['assistant'], 'and no more than 20000 characters');
});

test('the voters UI shows the panel to a signed in user with the chat', async () => {
  const html = fs.readFileSync(path.join(STATIC, 'index.html'), 'utf8').replace(/<script[^>]*><\/script>/g, '');
  // jsdom has no form.username, which the sign in page focuses after signing out, a silent console hides its error
  const dom = new JSDOM(html, { url: 'https://voters.test/#/', runScripts: 'outside-only', pretendToBeVisual: true, virtualConsole: new VirtualConsole() });
  windows.push(dom.window);
  dom.window.TextDecoder = TextDecoder;
  dom.window.scrollTo = () => {};
  dom.window.localStorage.setItem('voters-token', 'test-token');
  dom.window.fetch = async url => {
    const p = new URL(url, 'https://voters.test/').pathname;
    if (p === '/api/auth/me') return json(200, CHAT_USER);
    if (p === '/api/chat/status') return json(200, { available: true });
    if (p === '/api/clock') return json(200, { simNow: '2029-01-01T09:00:00', paused: true });
    return json(200, { content: [], totalElements: 0, totalPages: 0, number: 0, size: 10 });
  };
  for (const script of ['refsearch.js', 'chamber.js', 'chat.js', 'app.js']) {
    dom.window.eval(fs.readFileSync(path.join(STATIC, 'js', script), 'utf8'));
  }
  await wait(50);
  assert.ok(dom.window.document.querySelector('.chat-toggle'), 'the panel is shown');
  dom.window.document.getElementById('sign-out').click();
  await wait(20);
  assert.equal(dom.window.document.querySelector('.chat-toggle'), null, 'signing out removes it');
});
