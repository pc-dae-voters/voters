import { usePoll } from '../App.jsx';
import { sim, fmtDate, fmtNum } from '../api.js';

export default function ElectionsPage() {
  const [elections, error] = usePoll(() => sim('/elections'), 15000);
  return (
    <>
      <div className="page-head"><div><h1>Elections</h1><div className="muted">Upcoming and open elections, and how the simulator forecasts them</div></div>
        <a className="button" href="/#/elections/new">New election</a></div>
      {error && <div className="error">{error}</div>}
      <section className="card">
        {!elections ? <p className="muted">Loading…</p> : !elections.length ? <div className="empty">There are no upcoming elections. They can be called in the voter register.</div> :
          <div className="table-wrap"><table>
            <thead><tr><th scope="col">Election</th><th scope="col">Polling day</th><th scope="col">Status</th>
              <th scope="col" className="num">Contests</th><th scope="col" className="num">Candidates</th><th scope="col">Forecast</th></tr></thead>
            <tbody>{elections.map(e => <tr key={e.id}>
              <td><a href={`#/elections/${e.id}`}>{e.name}</a></td>
              <td>{fmtDate(e.electionDate)}</td>
              <td><span className={`pill status-${e.status.toLowerCase()}`}>{e.status.toLowerCase()}</span></td>
              <td className="num">{fmtNum(e.contests)}</td><td className="num">{fmtNum(e.candidates)}</td>
              <td>{e.hasForecast ? 'Set' : <span className="muted">Last result</span>}{e.locked && <span className="muted">, locked</span>}</td>
            </tr>)}</tbody></table></div>}
      </section>
    </>
  );
}
