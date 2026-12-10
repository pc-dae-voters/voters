import { useState } from 'react';
import { usePoll } from '../App.jsx';
import { sim, fmtRate, fmtDate } from '../api.js';

const PRESETS = [['REAL_TIME', 'Real time', 1], ['DAY_AN_HOUR', 'A day an hour', 24], ['DAY_A_MINUTE', 'A day a minute', 1440]];
// The slider is logarithmic, 0 to 100 for 1 to 1440 times real time
const toSlider = rate => Math.round(Math.log(rate) / Math.log(1440) * 100);
const fromSlider = v => Math.max(1, Math.round(Math.exp(v / 100 * Math.log(1440))));

export default function ClockPage({ canUpdate }) {
  const [clock, error, reload] = usePoll(() => sim('/clock'), 2000);
  const [slider, setSlider] = useState(null);
  const [message, setMessage] = useState(null);
  const [to, setTo] = useState('');

  const act = async (path, method, body, done) => {
    setMessage(null);
    try {
      await sim(path, { method, body });
      setMessage({ ok: true, text: done });
      setSlider(null);
      reload();
    } catch (e) {
      setMessage({ ok: false, text: e.message });
    }
  };

  if (!clock) return error ? <div className="error">{error}</div> : <p className="muted">Loading…</p>;
  const now = new Date(clock.simNow);
  const rate = slider === null ? clock.rate : fromSlider(slider);
  return (
    <>
      <div className="page-head"><div><h1>Clock</h1><div className="muted">The virtual date and time everything in the register runs on</div></div></div>
      <section className="card clock-card">
        <div className="big-time">{now.toLocaleDateString('en-GB', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' })}<span>{clock.simNow.slice(11, 19)}</span></div>
        <dl className="facts">
          <div><dt>Rate</dt><dd>{clock.paused ? 'Paused' : fmtRate(clock.effectiveRate)}</dd></div>
          {clock.effectiveRate !== clock.rate && <div><dt>Asked for</dt><dd>{fmtRate(clock.rate)}</dd></div>}
          <div><dt>Processed to</dt><dd>{fmtDate(clock.processedDate) || '–'}</dd></div>
          <div><dt>Lag</dt><dd>{clock.lagDays ?? 0} day{clock.lagDays === 1 ? '' : 's'}</dd></div>
        </dl>
        {clock.cappedBy && <p className="note">Slowed for polling day in <strong>{clock.cappedBy}</strong>, until the polls close.</p>}
        {!clock.managerAvailable && <p className="error">sim-manager isn't available, the simulated days aren't being processed.</p>}
        {clock.managerError && <p className="error">{clock.managerError}</p>}
      </section>

      {message && <div className={message.ok ? 'success' : 'error'} role="status">{message.text}</div>}

      <section className="card">
        <h2>Rate</h2>
        <div className="actions">
          {PRESETS.map(([preset, label, r]) => (
            <button key={preset} type="button" className={clock.rate === r ? 'primary' : ''} disabled={!canUpdate}
              aria-pressed={clock.rate === r} onClick={() => act('/clock/rate', 'PUT', { preset }, `The clock runs at ${fmtRate(r)}`)}>{label}</button>
          ))}
        </div>
        <label className="slider">Rate: {fmtRate(rate)} ({rate}× real time)
          <input type="range" min="0" max="100" value={slider ?? toSlider(clock.rate)} disabled={!canUpdate}
            onChange={e => setSlider(Number(e.target.value))} aria-valuetext={fmtRate(rate)} />
        </label>
        {slider !== null && <div className="actions">
          <button type="button" className="primary" onClick={() => act('/clock/rate', 'PUT', { rate }, `The clock runs at ${fmtRate(rate)}`)}>Set the rate</button>
          <button type="button" onClick={() => setSlider(null)}>Cancel</button></div>}
      </section>

      <section className="card">
        <h2>Advance</h2>
        <p className="muted">Moves the clock forward. The simulated days in between are processed as quickly as the workers can.</p>
        <div className="actions">
          {[1, 7, 30].map(days => <button key={days} type="button" disabled={!canUpdate}
            onClick={() => act('/clock/advance', 'POST', { days }, `Advanced ${days} day${days === 1 ? '' : 's'}`)}>+{days} day{days === 1 ? '' : 's'}</button>)}
        </div>
        <form className="filters" onSubmit={e => { e.preventDefault(); act('/clock/advance', 'POST', { to }, `Advanced to ${fmtDate(to)}`); }}>
          <label>To date<input type="date" value={to} min={clock.simNow.slice(0, 10)} onChange={e => setTo(e.target.value)} required disabled={!canUpdate} /></label>
          <button className="primary" disabled={!canUpdate || !to}>Advance</button>
        </form>
      </section>

      <section className="card">
        <h2>{clock.paused ? 'Paused' : 'Running'}</h2>
        <button type="button" disabled={!canUpdate} className={clock.paused ? 'primary' : ''}
          onClick={() => act('/clock/paused', 'PUT', { paused: !clock.paused }, clock.paused ? 'The clock is running' : 'The clock is paused')}>
          {clock.paused ? 'Resume' : 'Pause'}</button>
      </section>
    </>
  );
}
