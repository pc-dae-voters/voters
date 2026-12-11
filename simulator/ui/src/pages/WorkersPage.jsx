import { useState } from 'react';
import { usePoll } from '../App.jsx';
import { sim, fmtNum, fmtDate } from '../api.js';

export default function WorkersPage({ canUpdate }) {
  const [status, error, reload] = usePoll(() => sim('/workers'), 3000);
  const [count, setCount] = useState('');
  const [message, setMessage] = useState(null);

  const save = async e => {
    e.preventDefault();
    try {
      await sim('/workers', { method: 'PUT', body: { count: Number(count) } });
      setMessage({ ok: true, text: `${count} workers requested, the ranges change at the next simulated day` });
      setCount('');
      reload();
    } catch (err) {
      setMessage({ ok: false, text: err.message });
    }
  };

  if (!status) return error ? <div className="error">{error}</div> : <p className="muted">Loading…</p>;
  return (
    <>
      <div className="page-head"><div><h1>Workers</h1>
        <div className="muted">Each worker simulates a range of constituencies, balanced by voters · epoch {status.epoch}</div></div></div>
      {status.error && <div className="error">{status.error}</div>}
      {message && <div className={message.ok ? 'success' : 'error'} role="status">{message.text}</div>}
      <form className="card filters" onSubmit={save}>
        <label>Workers<input type="number" min="1" max="32" required value={count} placeholder={String(status.requestedWorkers)}
          onChange={e => setCount(e.target.value)} disabled={!canUpdate} /></label>
        <button className="primary" disabled={!canUpdate || !count}>Set</button>
        <span className="muted">{status.workers} running{status.requestedWorkers !== status.workers ? `, ${status.requestedWorkers} requested` : ''} · processed to {fmtDate(status.processedDate)}, {status.lagDays} day{status.lagDays === 1 ? '' : 's'} behind</span>
      </form>
      <section className="card">
        <div className="table-wrap"><table>
          <thead><tr><th scope="col">Worker</th><th scope="col">Constituencies</th><th scope="col" className="num">Voters</th>
            <th scope="col">Latest day</th><th scope="col">Status</th><th scope="col" className="num">Took</th><th scope="col">Events</th></tr></thead>
          <tbody>{status.shards.map(s => (
            <tr key={s.shard}>
              <td>sim-worker-{s.shard}</td>
              <td>{s.constituencies} <span className="muted">(ids {s.firstConstituencyId}–{s.lastConstituencyId})</span></td>
              <td className="num">{fmtNum(s.voters)}</td>
              <td>{s.task ? fmtDate(s.task.date) : '–'}</td>
              <td>{s.task ? <span className={`pill status-${s.task.status.toLowerCase()}`}>{s.task.status.toLowerCase()}</span> : '–'}
                {s.task?.attempts > 1 && <span className="muted"> attempt {s.task.attempts}</span>}
                {s.task?.error && <div className="hint error-text">{s.task.error}</div>}</td>
              <td className="num">{s.task?.seconds !== undefined ? `${s.task.seconds.toFixed(2)} s` : ''}</td>
              <td className="hint">{s.task?.counts ? Object.entries(s.task.counts).filter(([, v]) => v).map(([k, v]) => `${k} ${fmtNum(v)}`).join(', ') || 'none' : ''}</td>
            </tr>))}</tbody>
        </table></div>
      </section>
    </>
  );
}
