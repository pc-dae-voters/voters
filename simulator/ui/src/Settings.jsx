// A form for some of the simulator's settings, GET and PUT /api/simulator/config, checked against their ranges
import { useState } from 'react';
import { sim } from './api.js';

export function SettingsForm({ config, keys, canUpdate, onSaved }) {
  const [values, setValues] = useState({});
  const [message, setMessage] = useState(null);
  const changed = Object.keys(values).length > 0;

  const input = key => {
    const s = config.settings[key];
    const current = key in values ? values[key] : config.values[key];
    const set = v => setValues(prev => ({ ...prev, [key]: v }));
    const id = `s-${key}`;
    if (s.kind === 'boolean') {
      return <label key={key} className="check" htmlFor={id}><input id={id} type="checkbox" checked={Boolean(current)} disabled={!canUpdate}
        onChange={e => set(e.target.checked)} />{s.description}</label>;
    }
    if (s.kind === 'option') {
      return <label key={key} htmlFor={id}>{s.description}<select id={id} value={current ?? ''} disabled={!canUpdate}
        onChange={e => set(e.target.value)}>{s.options.map(o => <option key={o} value={o}>{o.replaceAll('_', ' ').toLowerCase()}</option>)}</select></label>;
    }
    return <label key={key} htmlFor={id}>{s.description}
      <input id={id} type="number" min={s.min} max={s.max} step={s.kind === 'integer' ? 1 : 'any'} value={current ?? ''} disabled={!canUpdate} required
        onChange={e => set(e.target.value === '' ? '' : Number(e.target.value))} />
      <span className="hint">{key} · {s.min} to {s.max}</span></label>;
  };

  const save = async e => {
    e.preventDefault();
    if (!e.currentTarget.reportValidity()) return;
    try {
      await sim('/config', { method: 'PUT', body: values });
      setMessage({ ok: true, text: 'Saved, the workers use the new settings from the next simulated day' });
      setValues({});
      onSaved();
    } catch (err) {
      setMessage({ ok: false, text: err.message });
    }
  };

  return (
    <form className="card" onSubmit={save} noValidate>
      <div className="form-grid">{keys.filter(k => config.settings[k]).map(input)}</div>
      {message && <div className={message.ok ? 'success' : 'error'} role="status">{message.text}</div>}
      {canUpdate && <div className="actions"><button className="primary" disabled={!changed}>Save</button>
        <button type="button" disabled={!changed} onClick={() => setValues({})}>Undo changes</button></div>}
    </form>
  );
}
