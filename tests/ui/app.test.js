// Tests of the web UI's forms and list filters finding records by name, app.js with refsearch.js, against a stub API
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { JSDOM } = require('jsdom');

const STATIC = path.join(__dirname, '../../voters-api/src/main/resources/static');
const wait = (ms = 0) => new Promise(resolve => setTimeout(resolve, ms));

const ME = {
  username: 'admin', name: 'Admin', context: {},
  permissions: Object.fromEntries(['candidates', 'contests', 'citizens', 'voters', 'parties', 'elections', 'marriages']
    .map(r => [r, ['READ', 'CREATE', 'UPDATE', 'DELETE']])),
};
const page = content => ({ content, totalElements: content.length, totalPages: 1, number: 0, size: 10 });
const CONTEST = { id: 651, constituency: 'Bristol West', election: 'General election 2029', electionDate: '2029-05-03', status: 'SCHEDULED' };
const JANES = [
  { id: 11, firstName: 'Jane', surname: 'Smith', gender: 'F', birthDate: '1980-01-02', statusDescription: 'Citizen', voterId: 101 },
  { id: 12, firstName: 'Jane', surname: 'Smith', gender: 'F', birthDate: '1999-07-30', statusDescription: 'Citizen', voterId: 102 },
];

// Answers the API's requests, recording them
function stubApi(requests) {
  return async (url, options = {}) => {
    const u = new URL(url, 'https://voters.test/');
    requests.push({ path: u.pathname.replace(/^\/api\//, ''), params: Object.fromEntries(u.searchParams), method: options.method || 'GET', body: options.body, requestId: options.headers?.['X-Request-ID'] });
    const p = u.pathname.replace(/^\/api\//, '');
    let body;
    if (p === 'auth/me') body = ME;
    else if (p === 'contests/651') body = CONTEST;
    else if (p === 'contests') body = page([CONTEST]);
    else if (p === 'citizens') body = page(JANES.filter(c => `${c.firstName} ${c.surname}`.toLowerCase().includes((u.searchParams.get('q') || '').toLowerCase())));
    else if (p === 'citizens/12') body = JANES[1];
    else if (p === 'voters/102') body = { id: 102, address: '1 High Street', postcode: 'BS8 1AA', constituencyName: 'Bristol West' };
    else if (p === 'parties') body = page([{ code: 'LAB', name: 'Labour' }]);
    else if (p === 'clock') body = { date: '2029-01-01' };
    else if (p === 'candidates' && options.method === 'POST') body = { id: 5, ...JSON.parse(options.body) };
    else if (p === 'candidates') body = page([]);
    else if (p === 'citizens/99') return { status: 500, statusText: 'Internal Server Error', headers: new Map([['X-Request-ID', 'from-header']]), json: async () => ({ detail: 'The database is unavailable', requestId: 'req-500' }) };
    else if (p === 'citizens/98') return { status: 503, statusText: 'Service Unavailable', headers: new Map([['X-Request-ID', 'from-header']]), json: async () => null };
    else return { status: 404, statusText: 'Not Found', json: async () => ({ detail: 'Not found' }) };
    return { status: 200, ok: true, json: async () => body };
  };
}

const windows = [];
test.afterEach(() => { windows.splice(0).forEach(w => w.close()); });

async function load(hash) {
  const html = fs.readFileSync(path.join(STATIC, 'index.html'), 'utf8').replace(/<script[^>]*><\/script>/g, '');
  const dom = new JSDOM(html, { url: `https://voters.test/${hash}`, runScripts: 'outside-only', pretendToBeVisual: true });
  windows.push(dom.window);
  const requests = [];
  const opened = [];
  dom.window.fetch = stubApi(requests);
  dom.window.open = url => opened.push(url);
  dom.window.scrollTo = () => {};
  dom.window.localStorage.setItem('voters-token', 'test-token');
  for (const script of ['refsearch.js', 'chamber.js', 'chat.js', 'app.js']) {
    dom.window.eval(fs.readFileSync(path.join(STATIC, 'js', script), 'utf8'));
  }
  await wait(20);
  const doc = dom.window.document;
  const type = async (input, text) => {
    input.value = text;
    input.dispatchEvent(new dom.window.Event('input'));
    await wait(250);
  };
  const mouse = (el, type) => el.dispatchEvent(new dom.window.MouseEvent(type, { bubbles: true }));
  return { dom, doc, requests, opened, type, mouse };
}

test('adding a candidate finds the citizen by name, not id', async () => {
  const t = await load('#/candidates/new?contestId=651');
  const contest = t.doc.getElementById('f-contestId');
  assert.equal(contest.value, 'Bristol West, General election 2029', 'the contest from the URL is shown by name');
  assert.equal(t.doc.querySelector('[name=contestId]').value, '651');

  const citizen = t.doc.getElementById('f-citizenId');
  assert.equal(citizen.type, 'search', 'the citizen is typed, not an id');
  await t.type(citizen, 'jane smith');
  const search = t.requests.filter(r => r.path === 'citizens').at(-1);
  assert.equal(search.params.q, 'jane smith');
  assert.equal(search.params.alive, 'true', 'only living citizens can stand');

  const options = [...t.doc.querySelectorAll('#f-citizenId-matches [role=option]')];
  assert.equal(options.length, 2);
  assert.match(options[1].textContent, /born 30 Jul 1999/);

  t.mouse(options[1], 'mouseover');
  await wait(20);
  const details = t.doc.getElementById('f-citizenId-details').textContent;
  assert.match(details, /1 High Street, BS8 1AA/, 'the details include the citizen\'s address, from their voter record');
  assert.match(details, /Bristol West/);

  t.mouse(options[1], 'dblclick');
  assert.deepEqual(t.opened, ['#/citizens/12']);

  t.mouse(options[1], 'click');
  t.doc.getElementById('f-partyCode').value = 'LAB';
  t.doc.getElementById('edit-form').dispatchEvent(new t.dom.window.Event('submit', { cancelable: true }));
  await wait(20);
  const post = t.requests.find(r => r.path === 'candidates' && r.method === 'POST');
  assert.deepEqual(JSON.parse(post.body), { contestId: 651, partyCode: 'LAB', citizenId: 12 }, 'the API is still given ids');
});

test('the form is not submitted until a citizen is chosen from the matches', async () => {
  const t = await load('#/candidates/new?contestId=651');
  await t.type(t.doc.getElementById('f-citizenId'), 'jane');
  t.doc.getElementById('f-partyCode').value = 'LAB';
  t.doc.getElementById('edit-form').dispatchEvent(new t.dom.window.Event('submit', { cancelable: true }));
  await wait(20);
  assert.equal(t.requests.filter(r => r.method === 'POST').length, 0);
});

test('list filters find the citizen by name and filter by their id', async () => {
  const t = await load('#/marriages');
  const input = t.doc.getElementById('filter-citizenId');
  await t.type(input, 'jane');
  t.mouse(t.doc.querySelector('#filter-citizenId-matches [data-i="1"]'), 'click');
  t.doc.getElementById('filters').dispatchEvent(new t.dom.window.Event('submit', { cancelable: true }));
  assert.match(t.dom.window.location.hash, /citizenId=12/);
});

test('a filter given an id shows the record\'s name', async () => {
  const t = await load('#/candidates?contestId=651');
  assert.equal(t.doc.getElementById('filter-contestId').value, 'Bristol West, General election 2029');
  const search = t.requests.filter(r => r.path === 'contests');
  await t.type(t.doc.getElementById('filter-contestId'), 'bris');
  const latest = t.requests.filter(r => r.path === 'contests').at(-1);
  assert.ok(t.requests.filter(r => r.path === 'contests').length > search.length);
  assert.equal(latest.params.constituency, 'bris', 'contests are found by their constituency\'s name');
});

test('a server error shows its request id, so a user can quote it', async () => {
  const t = await load('#/citizens/99');
  await wait(20);
  assert.match(t.doc.body.textContent, /The database is unavailable \(request id req-500\)/);
  const header = await load('#/citizens/98');
  await wait(20);
  assert.match(header.doc.body.textContent, /503 Service Unavailable \(request id from-header\)/);
});

test('a client error has no request id', async () => {
  const t = await load('#/citizens/404');
  await wait(20);
  assert.match(t.doc.body.textContent, /Not found/);
  assert.doesNotMatch(t.doc.body.textContent, /request id/);
});

test('each call sends a new request id', async () => {
  const t = await load('#/candidates?contestId=651');
  const ids = t.requests.map(r => r.requestId);
  assert.ok(ids.length > 1);
  for (const id of ids) assert.match(id, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  assert.equal(new Set(ids).size, ids.length, 'the ids are all different');
});
