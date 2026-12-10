import { useState } from 'react';
import { usePoll } from '../App.jsx';
import { sim } from '../api.js';
import { SettingsForm } from '../Settings.jsx';

const HOURS = Array.from({ length: 24 }, (_, h) => h);

// voting.hourlyWeights as an editable bar chart: each bar's weight can be typed or changed with the arrow keys
function WeightsEditor({ weights, canUpdate, onSaved }) {
  const [draft, setDraft] = useState(null);
  const [message, setMessage] = useState(null);
  const w = draft || Object.fromEntries(HOURS.map(h => [h, Number(weights[h] || 0)]));
  const total = HOURS.reduce((s, h) => s + w[h], 0) || 1;
  const max = Math.max(1, ...HOURS.map(h => w[h]));
  const set = (h, v) => setDraft({ ...w, [h]: Math.max(0, Math.min(1000, Number.isFinite(v) ? v : 0)) });

  const save = async () => {
    const body = Object.fromEntries(HOURS.filter(h => w[h] > 0).map(h => [String(h), w[h]]));
    try {
      await sim('/config', { method: 'PUT', body: { 'voting.hourlyWeights': body } });
      setMessage({ ok: true, text: 'Saved, used from the next polling day' });
      setDraft(null);
      onSaved();
    } catch (e) {
      setMessage({ ok: false, text: e.message });
    }
  };

  return (
    <section className="card">
      <div className="weights" role="group" aria-label="The share of the day's votes cast in each hour">
        {HOURS.map(h => (
          <div key={h} className="weight">
            <div className="weight-bar-area"><div className="weight-bar" style={{ height: `${w[h] / max * 100}%` }} /></div>
            <span className="weight-share">{w[h] ? `${Math.round(w[h] / total * 100)}%` : ''}</span>
            <input type="number" min="0" max="1000" step="1" value={w[h]} disabled={!canUpdate}
              aria-label={`Weight from ${String(h).padStart(2, '0')}:00`} onChange={e => set(h, Number(e.target.value))} />
            <span className="weight-hour">{String(h).padStart(2, '0')}</span>
          </div>
        ))}
      </div>
      <p className="hint">Weights are relative, the percentages are each hour's share of the day's votes. Polls are open from 07:00 to 22:00 unless an election says otherwise.</p>
      {message && <div className={message.ok ? 'success' : 'error'} role="status">{message.text}</div>}
      {canUpdate && <div className="actions"><button type="button" className="primary" disabled={!draft} onClick={save}>Save</button>
        <button type="button" disabled={!draft} onClick={() => setDraft(null)}>Undo changes</button></div>}
    </section>
  );
}

export default function VotingPage({ canUpdate }) {
  const [config, error, reload] = usePoll(() => sim('/config'), 0);
  return (
    <>
      <div className="page-head"><div><h1>Voting profile</h1><div className="muted">When simulated voters vote on polling day, and the defaults for elections without a forecast</div></div></div>
      {error && <div className="error">{error}</div>}
      {config && <>
        <WeightsEditor weights={config.values['voting.hourlyWeights'] || {}} canUpdate={canUpdate} onSaved={reload} />
        <SettingsForm config={config} keys={['voting.enabled', 'voting.defaultTurnout', 'voting.spoiltShare', 'voting.localNoise']} canUpdate={canUpdate} onSaved={reload} />
      </>}
    </>
  );
}
