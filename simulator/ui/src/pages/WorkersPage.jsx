import { useState } from 'react';
import { usePoll } from '../App.jsx';
import { sim, fmtNum, fmtDate } from '../api.js';

export default function WorkersPage({ canUpdate }) {
  const [status, error, reload] = usePoll(() => sim('/workers'), 3000);
  const [count, setCount] = useState('');
  const [message, setMessage] = useState(null);

  const request = async n => {
    try {
      await sim('/workers', { method: 'PUT', body: { count: n } });
      setMessage({ ok: true, text: n ? `${n} workers requested, the ranges change at the next simulated day`
        : 'The manager chooses the workers to keep up with the simulation' });
      setCount('');
      reload();
    } catch (err) {
      setMessage({ ok: false, text: err.message });
    }
  };
  const retry = async () => {
    try {
      const res = await sim('/workers/retry', { method: 'POST' });
      setMessage({ ok: true, text: res.retried ? `${res.retried} failed task${res.retried === 1 ? '' : 's'} queued again`
        : 'There are no failed tasks to retry' });
      reload();
    } catch (err) {
      setMessage({ ok: false, text: err.message });
    }
  };
  const failed = status?.shards?.some(s => s.task?.status === 'FAILED');
  const save = e => {
    e.preventDefault();
    request(Number(count));
  };

  if (!status) return error ? <div className="error">{error}</div> : <p className="muted">Loading…</p>;
  return (
    <>
      <div className="page-head"><div><h1>Workers</h1>
        <div className="muted">Each worker simulates a range of constituencies, balanced by voters · epoch {status.epoch}</div></div></div>
      {status.error && <div className="error">{status.error}</div>}
      {status.retrying && <div className="note" role="status">{status.retrying}</div>}
      {(status.error || failed) && <div className="card filters">
        <button type="button" className="primary" disabled={!canUpdate} onClick={retry}>Retry failed tasks</button>
        <span className="muted">The manager retries failed tasks by itself, a stopped one every 30 minutes; this runs them again now, with their attempts reset</span></div>}
      {message && <div className={message.ok ? 'success' : 'error'} role="status">{message.text}</div>}
      <form className="card filters" onSubmit={save}>
        <label>Workers<input type="number" min="1" max="32" required value={count} placeholder={String(status.requestedWorkers)}
          onChange={e => setCount(e.target.value)} disabled={!canUpdate} /></label>
        <button className="primary" disabled={!canUpdate || !count}>Set</button>
        <button type="button" disabled={!canUpdate || status.autoscale} onClick={() => request(0)}>Automatic</button>
        <span className="muted">{status.workers} running{status.requestedWorkers !== status.workers ? `, ${status.requestedWorkers} requested` : ''} · processed to {fmtDate(status.processedDate)}, {status.lagDays} day{status.lagDays === 1 ? '' : 's'} behind</span>
      </form>
      <p className="muted">{status.autoscale
        ? <>Automatic, {status.minWorkers} to {status.maxWorkers} workers{status.scaleReason ? `: ${status.scaleReason}` : ''}
          {status.daySeconds ? ` · a day takes ${status.daySeconds.toFixed(1)} s, ${(86400 / status.effectiveRate).toFixed(0)} s of real time` : ''}</>
        : 'Fixed, set Automatic for the manager to choose the workers to keep up with the simulation'}</p>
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
