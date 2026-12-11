import { useMemo, useState } from 'react';
import { usePoll } from '../App.jsx';
import { sim, fmtNum, fmtDate } from '../api.js';
import { SettingsForm } from '../Settings.jsx';

const GROUPS = [
  ['Births and deaths', ['births.perThousand', 'deaths.gompertzA', 'deaths.gompertzB', 'deaths.infant']],
  ['Registration', ['registration.at18Probability', 'registration.maxDelayDays']],
  ['Families and moves', ['marriages.perThousandAdults', 'divorces.perThousandMarriages', 'moves.perThousandHouseholds', 'moves.otherConstituencyShare']],
  ['Immigration', ['immigration.perThousand']],
  ['Nominations and polling day', ['nominations.daysBefore', 'nominations.autoFill', 'pollingDayMaxRate']],
];

const LABELS = { births: 'Births', deaths: 'Deaths', registered: 'Registered to vote', marriages: 'Marriages', divorces: 'Divorces',
  moves: 'Moves', movedOut: 'Moved to another range', immigrants: 'Immigrants', nominations: 'Nominations',
  usersAdded: 'Users added', usersRemoved: 'Users removed' };

// Daily totals of one kind of event, as bars, with a tooltip for each day
function EventsChart({ events, metric }) {
  const [hover, setHover] = useState(null);
  const W = 900, H = 180, L = 44, B = 24, T = 8;
  const values = events.map(e => e.counts[metric] || 0);
  const max = Math.max(1, ...values);
  const step = (W - L - 8) / Math.max(events.length, 1);
  const bw = Math.max(2, step - 2);
  const y = v => T + (1 - v / max) * (H - T - B);
  const ticks = [0, Math.round(max / 2), max];
  return (
    <div className="chart-wrap">
      <svg viewBox={`0 0 ${W} ${H}`} className="chart" role="img" aria-label={`${LABELS[metric] || metric} a day, ${events.length} days, up to ${fmtNum(max)}`}>
        {ticks.map(t => <g key={t}><line x1={L} x2={W - 8} y1={y(t)} y2={y(t)} className="grid" /><text x={L - 6} y={y(t) + 4} textAnchor="end" className="axis">{fmtNum(t)}</text></g>)}
        {events.map((e, i) => (
          <rect key={e.date} x={L + i * step + 1} y={y(values[i])} width={bw} height={Math.max(0, H - B - y(values[i]))} rx="2"
            className={`bar${hover === i ? ' hover' : ''}`} />
        ))}
        {events.map((e, i) => (
          <rect key={`hit-${e.date}`} x={L + i * step} y={T} width={step} height={H - T - B} fill="transparent"
            onMouseEnter={() => setHover(i)} onMouseLeave={() => setHover(null)} />
        ))}
        {events.length > 0 && <>
          <text x={L} y={H - 6} className="axis">{fmtDate(events[0].date)}</text>
          <text x={W - 8} y={H - 6} textAnchor="end" className="axis">{fmtDate(events[events.length - 1].date)}</text></>}
      </svg>
      {hover !== null && <div className="tip" style={{ left: `${Math.min(80, (L + hover * step) / W * 100)}%` }}>
        <strong>{fmtDate(events[hover].date)}</strong><br />{LABELS[metric] || metric}: {fmtNum(values[hover])}</div>}
    </div>
  );
}

export default function PopulationPage({ canUpdate }) {
  const [config, error, reload] = usePoll(() => sim('/config'), 0);
  const [events] = usePoll(() => sim('/events'), 30000);
  const metrics = useMemo(() => {
    const keys = new Set();
    (events || []).forEach(e => Object.keys(e.counts).forEach(k => keys.add(k)));
    return [...keys].sort((a, b) => (LABELS[a] || a).localeCompare(LABELS[b] || b));
  }, [events]);
  const [metric, setMetric] = useState(null);
  const shown = metric && metrics.includes(metric) ? metric : metrics.find(m => m === 'births') || metrics[0];

  return (
    <>
      <div className="page-head"><div><h1>Population</h1><div className="muted">How often people are born, die, register, marry and move, each simulated day</div></div></div>
      {error && <div className="error">{error}</div>}
      {config && GROUPS.map(([title, keys]) => <div key={title}><h2>{title}</h2>
        <SettingsForm config={config} keys={keys} canUpdate={canUpdate} onSaved={reload} /></div>)}
      <h2>Daily events</h2>
      <section className="card">
        {!events ? <p className="muted">Loading…</p> : !events.length ? <div className="empty">No simulated days have been processed yet.</div> : <>
          <div className="filters"><label>Show<select value={shown} onChange={e => setMetric(e.target.value)}>
            {metrics.map(m => <option key={m} value={m}>{LABELS[m] || m}</option>)}</select></label>
            <span className="muted">The last {events.length} days</span></div>
          <EventsChart events={events} metric={shown} />
          <details><summary>Table</summary><div className="table-wrap"><table>
            <thead><tr><th scope="col">Day</th>{metrics.map(m => <th key={m} scope="col" className="num">{LABELS[m] || m}</th>)}</tr></thead>
            <tbody>{[...events].reverse().map(e => <tr key={e.date}><td>{fmtDate(e.date)}</td>
              {metrics.map(m => <td key={m} className="num">{fmtNum(e.counts[m] || 0)}</td>)}</tr>)}</tbody></table></div></details>
        </>}
      </section>
    </>
  );
}
