// Draws the House of Commons as an SVG, in the Westminster layout: the Speaker's chair at the left, the government
// benches along the bottom and the opposition benches along the top, with the floor between. Each side is a grid of
// dots, filled column by column from the Speaker's end. Parties that don't take their seats and vacant seats are in
// blocks below. Used by the voters UI's parliament page and the simulator UI's projections.
//
//   renderChamber(svg, parliament, options) -> { focus(constituencyId) }
//
// parliament is GET /api/parliament's response, or the same shape: parties (code, name, colour, seats, abstains),
// members (constituencyId, constituency, name, partyCode, electedOn, …), vacancies (constituencyId, constituency,
// partyCode, byElectionDate), government and majorityNeeded. options:
//   rows       rows on each side, default 5
//   highlight  a party code: its dots are shown, the others dimmed; 'VACANT' highlights the vacant seats
//   onSelect   called with a seat ({member} or {vacancy}, plus party) when a dot is clicked or Enter is pressed
//   tooltip    false to turn off the tooltip
// Calling it again on the same SVG redraws it, and the seats that changed party since the last drawing are animated.
(function (root) {
  'use strict';

  const NS = 'http://www.w3.org/2000/svg';
  const GAP = 11; // between dot centres
  const R = 4.2; // dot radius
  const PARTY_GAP = 1; // empty columns between parties on a side
  const SPEAKER = 'SPK';

  const esc = v => String(v ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const el = (name, attrs = {}) => {
    const e = document.createElementNS(NS, name);
    for (const [k, v] of Object.entries(attrs)) if (v !== undefined && v !== null) e.setAttribute(k, v);
    return e;
  };
  const fmtDate = d => d ? new Date(d + 'T00:00:00').toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : '';

  // The seats on each side, with the parties in order
  function arrange(p) {
    const parties = Object.fromEntries((p.parties || []).map(x => [x.code, x]));
    const byParty = {};
    for (const m of p.members || []) (byParty[m.partyCode] ||= []).push(m);
    for (const list of Object.values(byParty)) list.sort((a, b) => a.constituency.localeCompare(b.constituency));
    const order = Object.keys(byParty).sort((a, b) => byParty[b].length - byParty[a].length || a.localeCompare(b));
    const party = code => parties[code] || { code, name: code, colour: '#8a8f98' };
    const seats = (codes) => codes.map(code => ({ party: party(code), seats: byParty[code].map(member => ({ member, party: party(code) })) }));
    const government = p.government && byParty[p.government] ? [p.government] : [];
    const abstaining = order.filter(c => party(c).abstains);
    const opposition = order.filter(c => c !== SPEAKER && !government.includes(c) && !abstaining.includes(c));
    const vacant = (p.vacancies || []).slice().sort((a, b) => a.constituency.localeCompare(b.constituency))
      .map(vacancy => ({ vacancy, party: party(vacancy.partyCode) }));
    return {
      speaker: (byParty[SPEAKER] || []).map(member => ({ member, party: party(SPEAKER) })),
      government: seats(government),
      opposition: seats(opposition),
      abstaining: seats(abstaining),
      vacant,
    };
  }

  // Lays a side's parties out column by column, returning each seat's column and row and the columns used
  function layoutSide(groups, rows) {
    const placed = [];
    let col = 0;
    groups.forEach((g, gi) => {
      if (gi > 0) col += PARTY_GAP;
      g.seats.forEach((s, i) => placed.push({ ...s, col: col + Math.floor(i / rows), row: i % rows }));
      col += Math.ceil(g.seats.length / rows);
    });
    return { placed, cols: col };
  }

  function seatLabel(s) {
    if (s.vacancy) {
      const v = s.vacancy;
      return `${v.constituency}: vacant, last held by ${s.party.name}${v.byElectionDate ? `, by-election ${fmtDate(v.byElectionDate)}` : ''}`;
    }
    const m = s.member;
    return `${m.name}, ${s.party.name}, ${m.constituency}${m.electedOn ? `, elected ${fmtDate(m.electedOn)}${m.byElection ? ' at a by-election' : ''}` : ''}`;
  }

  function seatKey(s) {
    return String((s.member || s.vacancy).constituencyId);
  }

  function summary(p) {
    const parts = (p.parties || []).filter(x => x.seats > 0).sort((a, b) => b.seats - a.seats).map(x => `${x.name} ${x.seats}`);
    if (p.vacant) parts.push(`${p.vacant} vacant`);
    return `House of Commons: ${parts.join(', ')}`;
  }

  function renderChamber(svg, parliament, options = {}) {
    const rows = options.rows || 5;
    const a = arrange(parliament);
    const gov = layoutSide(a.government, rows);
    const opp = layoutSide(a.opposition, rows);
    const majority = parliament.majorityNeeded || 326;
    const benchCols = Math.max(gov.cols, opp.cols, Math.ceil(majority / rows) + 2);

    const left = 70; // the Speaker's chair
    const top = 26;
    const floor = 34; // the gap between the sides
    const sideH = rows * GAP;
    const oppTop = top;
    const govTop = top + sideH + floor;
    const width = left + benchCols * GAP + 16;

    // Blocks below the benches: abstainers and vacant seats, 10 to a row
    const perRow = 20;
    const blocks = [];
    let blockTop = govTop + sideH + 40;
    const blockRows = n => Math.max(1, Math.ceil(n / perRow));
    const blockW = perRow * GAP;
    let blockX = left;
    const lower = [];
    for (const g of a.abstaining) lower.push({ title: `${g.party.name}, don't take their seats`, seats: g.seats });
    if (a.vacant.length) lower.push({ title: 'Vacant', seats: a.vacant });
    let blockH = 0;
    for (const b of lower) {
      if (blockX + blockW > width && blockX > left) { blockX = left; blockTop += blockH + 30; blockH = 0; }
      blocks.push({ ...b, x: blockX, y: blockTop });
      blockH = Math.max(blockH, blockRows(b.seats.length) * GAP);
      blockX += blockW + 30;
    }
    const height = (lower.length ? blockTop + blockH : govTop + sideH + 26) + 10;

    const previous = svg.__chamberSeats || {};
    svg.replaceChildren();
    svg.setAttribute('viewBox', `0 0 ${Math.max(width, blockX)} ${height}`);
    svg.setAttribute('preserveAspectRatio', 'xMinYMin meet');
    svg.setAttribute('role', 'group');
    svg.setAttribute('aria-label', summary(parliament));
    svg.classList.add('chamber');

    const label = (x, y, text, cls = 'chamber-label', anchor = 'start') => {
      const t = el('text', { x, y, class: cls, 'text-anchor': anchor });
      t.textContent = text;
      svg.appendChild(t);
    };
    label(left, oppTop - 10, 'Opposition benches');
    label(left, govTop + sideH + 18, 'Government benches');
    const floorY = oppTop + sideH + floor / 2;
    svg.appendChild(el('line', { x1: left, x2: left + benchCols * GAP, y1: floorY, y2: floorY, class: 'chamber-floor' }));

    // The Speaker's chair
    svg.appendChild(el('rect', { x: 12, y: floorY - 16, width: 44, height: 32, rx: 6, class: 'chamber-chair' }));
    label(34, floorY + 30, 'Speaker', 'chamber-label', 'middle');

    const dots = [];
    const current = {};
    const highlight = options.highlight;
    const add = (s, cx, cy) => {
      const vacant = Boolean(s.vacancy);
      const key = seatKey(s);
      const code = vacant ? 'VACANT' : s.party.code;
      current[key] = code;
      const dim = highlight && highlight !== code && !(highlight === s.party.code && !vacant);
      const c = el('circle', {
        cx, cy, r: R,
        class: `seat${vacant ? ' vacant' : ''}${dim ? ' dim' : ''}${previous[key] && previous[key] !== code ? ' changed' : ''}`,
        fill: vacant ? 'none' : s.party.colour,
        stroke: vacant ? s.party.colour : null,
        tabindex: '-1',
        role: 'button',
        'aria-label': seatLabel(s),
        'data-party': code,
        'data-constituency': key,
      });
      svg.appendChild(c);
      dots.push({ c, s, x: cx, y: cy });
    };

    for (const s of a.speaker) add(s, 34, floorY);
    // The opposition's first row faces the floor, so rows count upwards from it
    for (const s of opp.placed) add(s, left + s.col * GAP + GAP / 2, oppTop + (rows - 1 - s.row) * GAP + GAP / 2);
    for (const s of gov.placed) add(s, left + s.col * GAP + GAP / 2, govTop + s.row * GAP + GAP / 2);

    // The majority marker, after the column holding seat 326
    const markCol = Math.ceil(majority / rows);
    const mx = left + markCol * GAP;
    svg.appendChild(el('line', { x1: mx, x2: mx, y1: govTop - 4, y2: govTop + sideH + 4, class: 'chamber-majority' }));
    label(mx + 4, govTop + sideH + 18, `${majority} for a majority`, 'chamber-label majority');

    for (const b of blocks) {
      label(b.x, b.y - 8, `${b.title} (${b.seats.length})`);
      b.seats.forEach((s, i) => add(s, b.x + (i % perRow) * GAP + GAP / 2, b.y + Math.floor(i / perRow) * GAP + GAP / 2));
    }
    svg.__chamberSeats = current;

    // Tooltip, in the SVG's container
    const host = svg.parentElement;
    let tip = host.querySelector(':scope > .chamber-tip');
    if (options.tooltip !== false && !tip) {
      tip = document.createElement('div');
      tip.className = 'chamber-tip';
      tip.setAttribute('role', 'tooltip');
      tip.hidden = true;
      host.appendChild(tip);
    }
    const show = d => {
      if (!tip) return;
      const box = d.c.getBoundingClientRect();
      const hostBox = host.getBoundingClientRect();
      const m = d.s.member;
      tip.innerHTML = d.s.vacancy
        ? `<strong>${esc(d.s.vacancy.constituency)}</strong><br>Vacant, last held by ${esc(d.s.party.name)}${d.s.vacancy.byElectionDate ? `<br>By-election ${esc(fmtDate(d.s.vacancy.byElectionDate))}` : ''}`
        : `<strong>${esc(m.name)}</strong><br>${esc(d.s.party.name)}<br>${esc(m.constituency)}${m.electedOn ? `<br>Elected ${esc(fmtDate(m.electedOn))}${m.byElection ? ', by-election' : ''}` : ''}`;
      tip.hidden = false;
      const x = box.left - hostBox.left + box.width / 2;
      const y = box.top - hostBox.top;
      tip.style.left = `${Math.max(4, Math.min(x - tip.offsetWidth / 2, host.clientWidth - tip.offsetWidth - 4))}px`;
      tip.style.top = `${y - tip.offsetHeight - 8 < 0 ? y + box.height + 8 : y - tip.offsetHeight - 8}px`;
    };
    const hide = () => { if (tip) tip.hidden = true; };

    // Roving focus: one dot is in the tab order, arrow keys move to the nearest dot in that direction
    let active = dots.find(d => !d.c.classList.contains('dim')) || dots[0];
    if (active) active.c.setAttribute('tabindex', '0');
    const move = (from, dx, dy) => {
      let best = null;
      let bestScore = Infinity;
      for (const d of dots) {
        const ax = d.x - from.x;
        const ay = d.y - from.y;
        const along = dx ? ax * dx : ay * dy;
        if (along <= 0.5) continue;
        const across = dx ? Math.abs(ay) : Math.abs(ax);
        const score = along + across * 3;
        if (score < bestScore) { bestScore = score; best = d; }
      }
      return best;
    };
    const focusDot = d => {
      if (!d) return;
      if (active) active.c.setAttribute('tabindex', '-1');
      active = d;
      d.c.setAttribute('tabindex', '0');
      d.c.focus();
    };
    for (const d of dots) {
      d.c.addEventListener('mouseenter', () => show(d));
      d.c.addEventListener('mouseleave', hide);
      d.c.addEventListener('focus', () => show(d));
      d.c.addEventListener('blur', hide);
      d.c.addEventListener('click', () => { focusDot(d); options.onSelect?.(d.s); });
      d.c.addEventListener('keydown', e => {
        const dir = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[e.key];
        if (dir) {
          e.preventDefault();
          focusDot(move(d, ...dir));
        } else if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          options.onSelect?.(d.s);
        } else if (e.key === 'Escape') {
          hide();
        }
      });
    }

    return {
      focus(constituencyId) {
        focusDot(dots.find(d => seatKey(d.s) === String(constituencyId)));
      },
    };
  }

  root.renderChamber = renderChamber;
  if (typeof module !== 'undefined' && module.exports) module.exports = { renderChamber };
})(typeof window !== 'undefined' ? window : globalThis);
