import { useEffect, useMemo, useRef, useState } from 'react';
import { request, sim, fmtDate, fmtNum } from '../api.js';
import Chamber from '../Chamber.jsx';

const REGIONS = [['GB', 'Great Britain'], ['England', 'England'], ['Scotland', 'Scotland'], ['Wales', 'Wales'], ['Northern Ireland', 'Northern Ireland']];
const HIDDEN = new Set(['INVALID', 'SPK']);
const pct = f => f === undefined || f === null || f === '' ? '' : Math.round(f * 1000) / 10;
const frac = v => v === '' ? undefined : Math.round(Number(v) * 10) / 1000;
const signed = n => n > 0 ? `+${n}` : n < 0 ? `−${-n}` : '0';

// Removes the unset values, so only what was given is saved
function clean(s) {
  const out = {};
  if (s.turnout !== undefined) out.turnout = s.turnout;
  if (s.model) out.model = s.model;
  if (s.localNoise !== undefined) out.localNoise = s.localNoise;
  const shares = {};
  for (const [region, byParty] of Object.entries(s.shares || {})) {
    const set = Object.fromEntries(Object.entries(byParty || {}).filter(([, v]) => v !== undefined));
    if (Object.keys(set).length) shares[region] = set;
  }
  if (Object.keys(shares).length) out.shares = shares;
  if (s.turnoutByConstituency && Object.keys(s.turnoutByConstituency).length) out.turnoutByConstituency = s.turnoutByConstituency;
  return out;
}

export default function ForecastPage({ id, canUpdate }) {
  const [forecast, setForecast] = useState(null);
  const [parties, setParties] = useState([]);
  const [settings, setSettings] = useState({});
  const [region, setRegion] = useState('GB');
  const [projection, setProjection] = useState(null);
  const [projectionError, setProjectionError] = useState(null);
  const [message, setMessage] = useState(null);
  const [error, setError] = useState(null);
  const [dirty, setDirty] = useState(false);
  const timer = useRef(null);

  useEffect(() => {
    Promise.all([sim(`/elections/${id}/forecast`), request('/api/parties?size=200')]).then(([f, p]) => {
      setForecast(f);
      setSettings(f.settings || {});
      setParties(p.content.filter(x => !HIDDEN.has(x.code)));
    }).catch(e => setError(e.message));
  }, [id]);

  // Projects the seats from the settings being edited, a moment after the last change
  useEffect(() => {
    if (!forecast) return undefined;
    clearTimeout(timer.current);
    timer.current = setTimeout(() => {
      sim(`/elections/${id}/projection`, { method: 'POST', body: clean(settings) })
        .then(p => { setProjection(p); setProjectionError(null); })
        .catch(e => setProjectionError(e.message));
    }, 500);
    return () => clearTimeout(timer.current);
  }, [settings, forecast, id]);

  const locked = !canUpdate || forecast?.locked;
  const update = changes => { setSettings(prev => ({ ...prev, ...changes })); setDirty(true); setMessage(null); };
  const setShare = (code, value) => {
    const shares = { ...(settings.shares || {}) };
    shares[region] = { ...(shares[region] || {}), [code]: frac(value) };
    update({ shares });
  };
  const regionShares = settings.shares?.[region] || {};
  const total = Object.values(regionShares).reduce((s, v) => s + (v || 0), 0);
  const shown = useMemo(() => [...parties, { code: 'OTHER', name: 'Other parties', colour: '#9aa1ab' }], [parties]);

  const save = async () => {
    try {
      const f = await sim(`/elections/${id}/forecast`, { method: 'PUT', body: clean(settings) });
      setForecast(f);
      setDirty(false);
      setMessage({ ok: true, text: 'Forecast saved' });
    } catch (e) {
      setMessage({ ok: false, text: e.message });
    }
  };

  if (error) return <div className="error">{error}</div>;
  if (!forecast) return <p className="muted">Loading…</p>;
  return (
    <>
      <div className="page-head"><div><div className="crumbs"><a href="#/elections">Elections</a></div>
        <h1>{forecast.name}</h1>
        <div className="muted">Polling day {fmtDate(forecast.electionDate)} · <a href={`/#/elections/${id}`}>in the voter register</a>
          {forecast.locked && ' · polling day has started, the forecast is locked'}</div></div>
        {canUpdate && <div className="actions"><button type="button" className="primary" disabled={locked || !dirty} onClick={save}>Save forecast</button>
          <button type="button" disabled={!dirty} onClick={() => { setSettings(forecast.settings || {}); setDirty(false); }}>Undo changes</button></div>}
      </div>
      {message && <div className={message.ok ? 'success' : 'error'} role="status">{message.text}</div>}
      {!forecast.settings && !dirty && <p className="note">No forecast is set: the constituencies' last results are used, with the default turnout.</p>}

      <div className="forecast-grid">
        <section className="card">
          <h2>Forecast</h2>
          <div className="form-grid">
            <label>Turnout, %<input type="number" min="0" max="100" step="0.1" value={pct(settings.turnout)} disabled={locked}
              onChange={e => update({ turnout: frac(e.target.value) })} placeholder="default" /></label>
            <label>Model<select value={settings.model || 'PROPORTIONAL'} disabled={locked} onChange={e => update({ model: e.target.value })}>
              <option value="PROPORTIONAL">Proportional</option><option value="UNIFORM">Uniform swing</option></select>
              <span className="hint">{(settings.model || 'PROPORTIONAL') === 'PROPORTIONAL' ? 'Each party\'s vote changes in proportion to its national change' : 'Each party\'s national change is added in every constituency'}</span></label>
            <label>Local swing, %<input type="number" min="0" max="20" step="0.1" value={pct(settings.localNoise)} disabled={locked}
              onChange={e => update({ localNoise: frac(e.target.value) })} placeholder="default" /></label>
          </div>
          <h3>Vote shares</h3>
          <div className="tabs" role="tablist">{REGIONS.map(([r, label]) => <button key={r} type="button" role="tab" aria-selected={region === r}
            className={region === r ? 'active' : ''} onClick={() => setRegion(r)}>{label}{settings.shares?.[r] && Object.values(settings.shares[r]).some(v => v !== undefined) ? ' •' : ''}</button>)}</div>
          <p className="hint">{region === 'GB' ? 'Shares across Great Britain. Leave a party empty to keep its last result.' : `Overrides within ${region}.`}{region === 'Northern Ireland' ? ' Northern Ireland keeps its last results unless shares are given.' : ''}</p>
          <div className="table-wrap"><table className="shares">
            <thead><tr><th scope="col">Party</th><th scope="col" className="num">Share, %</th></tr></thead>
            <tbody>{shown.map(p => <tr key={p.code}>
              <td><span className="swatch" style={{ background: p.colour }} aria-hidden="true" />{p.name}</td>
              <td className="num"><input type="number" min="0" max="100" step="0.1" value={pct(regionShares[p.code])} disabled={locked}
                aria-label={`${p.name}'s share in ${region}`} onChange={e => setShare(p.code, e.target.value)} /></td></tr>)}</tbody>
            <tfoot><tr><th scope="row">Total</th><td className={`num${total > 1.0001 ? ' error-text' : ''}`}>{pct(total) || 0}%</td></tr></tfoot>
          </table></div>
        </section>

        <section className="card">
          <h2>Projected result</h2>
          {projectionError && <div className="error">{projectionError}</div>}
          {!projection && !projectionError && <p className="muted">Projecting…</p>}
          {projection && <>
            <p>{projection.hung ? 'Hung parliament' : `${projection.parties.find(p => p.code === projection.government)?.name || projection.government} majority`}
              {projection.workingMajority !== undefined && ` · working majority ${fmtNum(projection.workingMajority)}`}</p>
            <Chamber parliament={projection} />
            <div className="table-wrap"><table>
              <thead><tr><th scope="col">Party</th><th scope="col" className="num">Seats</th><th scope="col" className="num">Change</th><th scope="col" className="num">Vote share</th></tr></thead>
              <tbody>{projection.parties.filter(p => p.seats || p.change).map(p => <tr key={p.code}>
                <td><span className="swatch" style={{ background: p.colour }} aria-hidden="true" />{p.name}</td>
                <td className="num">{fmtNum(p.seats)}</td><td className="num">{signed(p.change || 0)}</td>
                <td className="num">{p.share !== undefined && p.share !== null ? `${pct(p.share)}%` : ''}</td></tr>)}</tbody></table></div>
            {projection.contests?.length > 0 && <details><summary>Constituencies ({fmtNum(projection.contests.length)})</summary>
              <div className="table-wrap"><table>
                <thead><tr><th scope="col">Constituency</th><th scope="col">Projected winner</th><th scope="col" className="num">Margin</th><th scope="col">Was</th></tr></thead>
                <tbody>{projection.contests.map(c => <tr key={c.constituencyId}><td>{c.constituency}</td><td>{c.winnerName || c.winner}</td>
                  <td className="num">{pct(c.margin)}%</td><td>{c.previous || ''}</td></tr>)}</tbody></table></div></details>}
          </>}
        </section>
      </div>
    </>
  );
}
