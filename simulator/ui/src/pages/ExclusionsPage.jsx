import { useState } from 'react';
import { usePoll } from '../App.jsx';
import { sim } from '../api.js';

export default function ExclusionsPage({ canUpdate }) {
  const [list, error, reload] = usePoll(() => sim('/exclusions'), 0);
  const [message, setMessage] = useState(null);

  const add = async e => {
    e.preventDefault();
    const form = e.currentTarget;
    try {
      await sim('/exclusions', { method: 'POST', body: { citizenId: Number(form.citizenId.value), reason: form.reason.value.trim() || null } });
      setMessage({ ok: true, text: `Citizen ${form.citizenId.value} is excluded` });
      form.reset();
      reload();
    } catch (err) {
      setMessage({ ok: false, text: err.message });
    }
  };
  const remove = async id => {
    try {
      await sim(`/exclusions?citizenId=${id}`, { method: 'DELETE' });
      setMessage({ ok: true, text: `Citizen ${id} is no longer excluded` });
      reload();
    } catch (err) {
      setMessage({ ok: false, text: err.message });
    }
  };

  return (
    <>
      <div className="page-head"><div><h1>Exclusions</h1>
        <div className="muted">Citizens the simulator never acts for: it doesn't move, marry, nominate or vote for them, or end their lives</div></div></div>
      {message && <div className={message.ok ? 'success' : 'error'} role="status">{message.text}</div>}
      {canUpdate && <form className="card filters" onSubmit={add}>
        <label>Citizen ID<input name="citizenId" type="number" min="1" required /></label>
        <label className="grow">Reason<input name="reason" maxLength="255" placeholder="e.g. a test person" /></label>
        <button className="primary">Exclude</button>
      </form>}
      <section className="card">
        {error && <div className="error">{error}</div>}
        {list && (list.length ? <div className="table-wrap"><table>
          <thead><tr><th scope="col">Citizen</th><th scope="col">Name</th><th scope="col">Reason</th><th></th></tr></thead>
          <tbody>{list.map(x => <tr key={x.citizenId}>
            <td><a href={`/#/citizens/${x.citizenId}`}>{x.citizenId}</a></td><td>{x.name}</td><td>{x.reason}</td>
            <td>{canUpdate && <button type="button" onClick={() => remove(x.citizenId)} aria-label={`Stop excluding ${x.name}`}>Remove</button>}</td>
          </tr>)}</tbody></table></div> : <div className="empty">No citizens are excluded.</div>)}
      </section>
    </>
  );
}
