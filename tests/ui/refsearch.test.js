// Tests of refsearch.js, the web UI's search for a reference field's record by name
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { JSDOM } = require('jsdom');
const { refSearch } = require(path.join(__dirname, '../../voters-api/src/main/resources/static/js/refsearch.js'));

const CITIZENS = [
  { id: 1, name: 'Jane Smith', born: '1980-01-02' },
  { id: 2, name: 'Jane Smith', born: '1999-07-30' },
  { id: 3, name: 'John Smithson', born: '1975-03-04' },
];

const tick = () => new Promise(resolve => setTimeout(resolve, 0));

// A field with the search attached, records are searched for by name in CITIZENS
function setup({ value = '', search, details } = {}) {
  const dom = new JSDOM(`<form><input type="hidden" name="citizenId" value="${value}"><input type="search" id="f-citizenId">
    <ul id="f-citizenId-matches"></ul><div id="f-citizenId-details"></div><span id="f-citizenId-out"></span></form>`);
  const doc = dom.window.document;
  const opened = [];
  const searches = [];
  const el = id => doc.getElementById(id);
  const ref = refSearch({
    input: el('f-citizenId'), hidden: doc.querySelector('[name=citizenId]'), list: el('f-citizenId-matches'),
    details: el('f-citizenId-details'), out: el('f-citizenId-out'),
  }, {
    noun: 'citizen',
    delay: 0,
    search: search || (async text => {
      searches.push(text);
      return CITIZENS.filter(c => c.name.toLowerCase().includes(text.toLowerCase()));
    }),
    get: async id => {
      const c = CITIZENS.find(r => String(r.id) === String(id));
      if (!c) throw new Error('not found');
      return c;
    },
    idOf: r => r.id,
    label: r => r.name,
    summary: r => `born ${r.born}`,
    details: details || (async r => [['Citizen ID', r.id], ['Born', r.born], ['Died', null]]),
    url: id => `#/citizens/${id}`,
    open: url => opened.push(url),
  });
  const type = async text => {
    el('f-citizenId').value = text;
    el('f-citizenId').dispatchEvent(new dom.window.Event('input'));
    await new Promise(resolve => setTimeout(resolve, 5));
    await tick();
  };
  const key = k => el('f-citizenId').dispatchEvent(new dom.window.KeyboardEvent('keydown', { key: k, cancelable: true }));
  const mouse = (type, i) => doc.querySelector(`[data-i="${i}"]`).dispatchEvent(new dom.window.MouseEvent(type, { bubbles: true }));
  return { dom, doc, el, ref, type, key, mouse, opened, searches, hidden: doc.querySelector('[name=citizenId]') };
}

test('lists the matches for the typed text with a summary of each', async () => {
  const t = setup();
  await t.type('jane');
  const options = [...t.doc.querySelectorAll('[role=option]')];
  assert.deepEqual(options.map(o => o.querySelector('.ref-label').textContent), ['Jane Smith', 'Jane Smith']);
  assert.deepEqual(options.map(o => o.querySelector('.ref-summary').textContent), ['born 1980-01-02', 'born 1999-07-30']);
  assert.equal(t.el('f-citizenId-matches').hidden, false);
  assert.equal(t.el('f-citizenId').getAttribute('aria-expanded'), 'true');
  assert.equal(t.hidden.value, '', 'two citizens have the name, so neither is chosen');
});

test('needs a match to be chosen before the form is valid', async () => {
  const t = setup();
  await t.type('jane');
  assert.equal(t.el('f-citizenId').validationMessage, 'Choose a citizen from the list');
  t.mouse('click', 1);
  assert.equal(t.el('f-citizenId').validationMessage, '');
});

test('says when nothing matches', async () => {
  const t = setup();
  await t.type('nobody');
  assert.equal(t.doc.querySelector('.ref-none').textContent, 'No citizen matches');
  assert.equal(t.el('f-citizenId-out').textContent, 'No citizen matches');
});

test('hovering over a match shows its details', async () => {
  const t = setup();
  await t.type('jane');
  t.mouse('mouseover', 1);
  await tick();
  const details = t.el('f-citizenId-details');
  assert.equal(details.hidden, false);
  assert.deepEqual([...details.querySelectorAll('dt')].map(d => d.textContent), ['Citizen ID', 'Born'], 'empty details are left out');
  assert.deepEqual([...details.querySelectorAll('dd')].map(d => d.textContent), ['2', '1999-07-30']);
  assert.ok(t.doc.querySelector('[data-i="1"]').classList.contains('active'));
});

test('a slow details request does not replace a later match\'s details', async () => {
  let release;
  const slow = new Promise(resolve => { release = resolve; });
  const t = setup({ details: r => (r.id === 1 ? slow.then(() => [['Born', 'stale']]) : Promise.resolve([['Born', r.born]])) });
  await t.type('jane');
  t.mouse('mouseover', 0);
  t.mouse('mouseover', 1);
  await tick();
  release();
  await tick();
  assert.equal(t.el('f-citizenId-details').querySelector('dd').textContent, '1999-07-30');
});

test('clicking a match chooses it, keeping the list open to compare others', async () => {
  const t = setup();
  let changed = 0;
  t.hidden.addEventListener('change', () => changed++);
  await t.type('jane');
  t.mouse('click', 1);
  assert.equal(t.hidden.value, '2');
  assert.equal(t.el('f-citizenId').value, 'Jane Smith');
  assert.equal(t.doc.querySelector('[data-i="1"]').getAttribute('aria-selected'), 'true');
  assert.equal(t.doc.querySelector('[data-i="0"]').getAttribute('aria-selected'), 'false');
  assert.equal(t.el('f-citizenId-matches').hidden, false);
  assert.equal(changed, 1);
  const link = t.el('f-citizenId-out').querySelector('a');
  assert.equal(link.getAttribute('href'), '#/citizens/2');
  assert.equal(link.getAttribute('target'), '_blank');
  assert.match(t.el('f-citizenId-out').textContent, /Open Jane Smith · born 1999-07-30/);
});

test('double-clicking a match opens its record in a new window', async () => {
  const t = setup();
  await t.type('jane');
  t.mouse('dblclick', 0);
  assert.deepEqual(t.opened, ['#/citizens/1']);
});

test('the arrow keys move through the matches and Enter chooses one', async () => {
  const t = setup();
  await t.type('smith');
  t.key('ArrowDown');
  t.key('ArrowDown');
  t.key('ArrowDown');
  assert.ok(t.doc.querySelector('[data-i="2"]').classList.contains('active'));
  assert.equal(t.el('f-citizenId').getAttribute('aria-activedescendant'), 'f-citizenId-matches-2');
  t.key('ArrowDown');
  assert.ok(t.doc.querySelector('[data-i="0"]').classList.contains('active'), 'moving past the last match wraps round');
  t.key('ArrowUp');
  const enter = new t.dom.window.KeyboardEvent('keydown', { key: 'Enter', cancelable: true });
  t.el('f-citizenId').dispatchEvent(enter);
  assert.ok(enter.defaultPrevented, 'Enter chooses the match rather than submitting the form');
  assert.equal(t.hidden.value, '3');
  assert.equal(t.el('f-citizenId-matches').hidden, true);
});

test('Escape closes the list without choosing', async () => {
  const t = setup();
  await t.type('smith');
  t.key('ArrowDown');
  t.key('Escape');
  assert.equal(t.el('f-citizenId-matches').hidden, true);
  assert.equal(t.el('f-citizenId-details').hidden, true);
  assert.equal(t.hidden.value, '');
});

test('typing a name only one record has chooses it', async () => {
  const t = setup();
  await t.type('john smithson');
  assert.equal(t.hidden.value, '3');
  assert.equal(t.el('f-citizenId').validationMessage, '');
});

test('changing the text after choosing clears the choice', async () => {
  const t = setup();
  await t.type('john smithson');
  await t.type('john smiths');
  assert.equal(t.hidden.value, '');
  assert.equal(t.ref.chosen, null);
});

test('only the latest search\'s matches are shown', async () => {
  const pending = {};
  const t = setup({ search: text => new Promise(resolve => { pending[text] = resolve; }) });
  await t.type('ja');
  await t.type('john');
  pending.john([CITIZENS[2]]);
  await tick();
  pending.ja([CITIZENS[0], CITIZENS[1]]);
  await tick();
  assert.deepEqual(t.ref.matches.map(r => r.id), [3]);
});

test('shows the name of the record the field starts with', async () => {
  const t = setup({ value: '3' });
  await t.ref.ready;
  assert.equal(t.el('f-citizenId').value, 'John Smithson');
  assert.equal(t.hidden.value, '3');
});

test('keeps an id it can\'t find, so saving does not drop it', async () => {
  const t = setup({ value: '99' });
  await t.ref.ready;
  assert.equal(t.hidden.value, '99');
  assert.equal(t.el('f-citizenId-out').textContent, 'Citizen 99, which you can\'t see');
});
