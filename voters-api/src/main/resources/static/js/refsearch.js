// A field that refers to another record, found by typing part of its name rather than its id. The matches are listed
// under the field with a summary of each, e.g. a citizen's date of birth. Hovering over, clicking or moving to a match
// with the arrow keys shows its details, clicking it or pressing Enter chooses it, and double-clicking it opens its
// record in a new window. The chosen record's id is put in the hidden input, which is what the form submits, so the
// API is still given ids. Used by app.js, and loaded by tests/ui in Node, so it uses only the DOM it is given.
'use strict';

(function (root) {
  const escape = v => String(v ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  // Attaches the search to a field's elements:
  //   input    the visible text input
  //   hidden   the input holding the chosen record's id
  //   list     an empty element for the matches
  //   details  an empty element for the highlighted or chosen match's details
  //   out      an element for a link to the chosen record, or a message
  // and options:
  //   noun         what the field refers to, e.g. 'citizen'
  //   search       text => a promise of up to a page of matching records
  //   get          id => a promise of the record
  //   idOf, label  a record's id and name
  //   summary      a record => a short line of text telling matches with the same name apart, optional
  //   details      a record => a promise of [label, value] pairs, its details, optional
  //   url          an id => the record's page, opened by double-click
  //   open         (url) => opens the record's page in a new window
  //   delay        milliseconds to wait for typing to stop before searching, default 200
  // Returns the search, whose methods the tests use.
  function refSearch(els, opts) {
    const { input, hidden, list, details, out } = els;
    const doc = input.ownerDocument;
    const delay = opts.delay ?? 200;
    const listId = list.id || `${input.id || 'ref'}-matches`;
    list.id = listId;
    list.setAttribute('role', 'listbox');
    list.hidden = true;
    details.hidden = true;
    input.setAttribute('role', 'combobox');
    input.setAttribute('aria-autocomplete', 'list');
    input.setAttribute('aria-expanded', 'false');
    input.setAttribute('aria-controls', listId);
    input.autocomplete = 'off';

    let matches = [];
    let active = -1;
    let chosen = null;
    let latest = 0;
    let timer = null;
    let detailFor = null;

    const validity = () => input.setCustomValidity(input.value.trim() && !chosen ? `Choose a ${opts.noun} from the list` : '');

    const showOut = () => {
      if (chosen) {
        const summary = opts.summary ? opts.summary(chosen) : '';
        out.innerHTML = `<a href="${escape(opts.url(opts.idOf(chosen)))}" target="_blank" rel="noopener">Open ${escape(opts.label(chosen))}</a>${summary ? ` · ${escape(summary)}` : ''}`;
      } else if (input.value.trim() && !list.hidden && !matches.length) {
        out.textContent = `No ${opts.noun} matches`;
      } else {
        out.textContent = input.value.trim() ? '' : `Type part of the ${opts.noun}'s name`;
      }
    };

    // Shows the record's details, the latest record asked for wins
    const showDetails = async r => {
      detailFor = r;
      if (!r) { details.hidden = true; details.innerHTML = ''; return; }
      const head = `<div class="ref-details-head">${escape(opts.label(r))}</div>`;
      details.innerHTML = head + (opts.summary ? `<div class="muted">${escape(opts.summary(r))}</div>` : '');
      details.hidden = false;
      if (!opts.details) return;
      let pairs;
      try {
        pairs = await opts.details(r);
      } catch {
        pairs = [];
      }
      if (detailFor !== r) return;
      details.innerHTML = head + `<dl class="fields">${pairs.filter(([, v]) => v !== null && v !== undefined && v !== '')
        .map(([k, v]) => `<dt>${escape(k)}</dt><dd>${escape(v)}</dd>`).join('')}</dl>`;
    };

    const highlight = i => {
      active = i;
      list.querySelectorAll('[role=option]').forEach((li, j) => li.classList.toggle('active', j === i));
      const li = list.querySelector(`[data-i="${i}"]`);
      if (li) {
        input.setAttribute('aria-activedescendant', li.id);
        li.scrollIntoView?.({ block: 'nearest' });
      } else {
        input.removeAttribute('aria-activedescendant');
      }
      showDetails(matches[i] ?? chosen);
    };

    const open = () => { list.hidden = false; input.setAttribute('aria-expanded', 'true'); };
    const close = () => {
      list.hidden = true;
      input.setAttribute('aria-expanded', 'false');
      input.removeAttribute('aria-activedescendant');
      active = -1;
      showDetails(null);
      showOut();
    };

    const choose = r => {
      chosen = r;
      hidden.value = r ? opts.idOf(r) : '';
      if (r) input.value = opts.label(r);
      list.querySelectorAll('[role=option]').forEach(li => li.setAttribute('aria-selected', String(matches[li.dataset.i] === r)));
      validity();
      showOut();
      hidden.dispatchEvent(new doc.defaultView.Event('change', { bubbles: true }));
    };

    const render = () => {
      list.innerHTML = matches.length
        ? matches.map((r, i) => `<li role="option" id="${listId}-${i}" data-i="${i}" aria-selected="${r === chosen}" title="Click to choose, double-click to open in a new window">
            <span class="ref-label">${escape(opts.label(r))}</span>${opts.summary ? `<span class="ref-summary">${escape(opts.summary(r))}</span>` : ''}</li>`).join('')
        : `<li class="ref-none">No ${escape(opts.noun)} matches</li>`;
      open();
      highlight(matches.length === 1 ? 0 : -1);
      showOut();
    };

    // Searches for the input's text, the latest search wins
    const search = async () => {
      const text = input.value.trim();
      const mine = ++latest;
      if (!text) { matches = []; close(); return; }
      let found;
      try {
        found = await opts.search(text);
      } catch {
        if (mine === latest) { out.textContent = `Couldn't search for the ${opts.noun}`; }
        return;
      }
      if (mine !== latest) return;
      matches = found;
      // Typing a name exactly chooses it, when no other match has that name
      const same = matches.filter(r => opts.label(r).toLowerCase() === text.toLowerCase());
      if (same.length === 1) choose(same[0]);
      render();
    };

    const optionOf = e => {
      const li = e.target.closest?.('[role=option]');
      return li ? Number(li.dataset.i) : -1;
    };

    input.addEventListener('input', () => {
      if (chosen && input.value !== opts.label(chosen)) choose(null);
      validity();
      clearTimeout(timer);
      timer = setTimeout(search, delay);
    });
    input.addEventListener('keydown', e => {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault();
        if (list.hidden) { if (matches.length) render(); return; }
        if (!matches.length) return;
        const step = e.key === 'ArrowDown' ? 1 : -1;
        highlight((active + step + matches.length) % matches.length);
      } else if (e.key === 'Enter' && !list.hidden) {
        e.preventDefault();
        if (matches[active]) choose(matches[active]);
        close();
      } else if (e.key === 'Escape' && !list.hidden) {
        e.preventDefault();
        close();
      }
    });
    input.addEventListener('blur', () => close());
    // Keeps the focus in the input, so clicking a match doesn't close the list first
    list.addEventListener('mousedown', e => e.preventDefault());
    list.addEventListener('mouseover', e => { const i = optionOf(e); if (i >= 0 && i !== active) highlight(i); });
    list.addEventListener('click', e => { const i = optionOf(e); if (i >= 0) { choose(matches[i]); highlight(i); } });
    list.addEventListener('dblclick', e => { const i = optionOf(e); if (i >= 0) opts.open(opts.url(opts.idOf(matches[i]))); });

    // Shows the name of the record the field starts with, e.g. a contest when adding one of its candidates
    const ready = hidden.value
      ? opts.get(hidden.value).then(r => { choose(r); }, () => {
        // Kept, so saving a record doesn't drop a reference the user can't see
        out.textContent = `${opts.noun[0].toUpperCase()}${opts.noun.slice(1)} ${hidden.value}, which you can't see`;
      })
      : Promise.resolve(showOut());

    return { search, choose, close, ready, get matches() { return matches; }, get chosen() { return chosen; } };
  }

  root.refSearch = refSearch;
  if (typeof module !== 'undefined') module.exports = { refSearch };
}(typeof window !== 'undefined' ? window : globalThis));
