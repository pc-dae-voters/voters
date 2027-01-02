// The simulator UI, see docs/spec/elections.md section 10.4. Routes are in the URL's hash:
//   #/clock  #/workers  #/population  #/elections  #/elections/<id>  #/voting  #/exclusions
import { useCallback, useEffect, useState } from 'react';
import { request, sim, token, whenSignedOut, fmtRate, SignedOut } from './api.js';
import Chat from './Chat.jsx';
import ClockPage from './pages/ClockPage.jsx';
import WorkersPage from './pages/WorkersPage.jsx';
import PopulationPage from './pages/PopulationPage.jsx';
import ElectionsPage from './pages/ElectionsPage.jsx';
import ForecastPage from './pages/ForecastPage.jsx';
import VotingPage from './pages/VotingPage.jsx';
import ExclusionsPage from './pages/ExclusionsPage.jsx';

const PAGES = [
  ['clock', 'Clock'], ['workers', 'Workers'], ['population', 'Population'], ['elections', 'Elections'],
  ['voting', 'Voting profile'], ['exclusions', 'Exclusions'],
];

function useHash() {
  const [hash, setHash] = useState(location.hash);
  useEffect(() => {
    const f = () => setHash(location.hash);
    window.addEventListener('hashchange', f);
    return () => window.removeEventListener('hashchange', f);
  }, []);
  return hash.replace(/^#\/?/, '').split('/');
}

// Calls load now and every ms milliseconds while the component is shown
export function usePoll(load, ms, deps = []) {
  const [data, setData] = useState(null);
  const [error, setError] = useState(null);
  const run = useCallback(async () => {
    try {
      setData(await load());
      setError(null);
    } catch (e) {
      if (!(e instanceof SignedOut)) setError(e.message);
    }
  }, deps); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    run();
    if (!ms) return undefined;
    const timer = setInterval(run, ms);
    return () => clearInterval(timer);
  }, [run, ms]);
  return [data, error, run];
}

function Login({ message, onSignedIn }) {
  const [error, setError] = useState(message);
  const [busy, setBusy] = useState(false);
  const submit = async e => {
    e.preventDefault();
    const form = e.currentTarget;
    setBusy(true);
    setError(null);
    try {
      const result = await request('/api/auth/login', { method: 'POST', body: { username: form.username.value.trim(), password: form.password.value } });
      token.set(result.token);
      onSignedIn(result.user);
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };
  return (
    <form className="card login" onSubmit={submit}>
      <h1>Sign in</h1>
      <p className="muted">Sign in with your voter register account. The simulator needs its own role.</p>
      {error && <div className="error">{error}</div>}
      <label>Username<input name="username" autoComplete="username" required autoFocus /></label>
      <label>Password<input name="password" type="password" autoComplete="current-password" required /></label>
      <button className="primary" disabled={busy}>Sign in</button>
    </form>
  );
}

function HeaderClock() {
  const [clock] = usePoll(() => sim('/clock'), 5000);
  if (!clock) return null;
  const day = new Date(clock.simNow).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
  return (
    <div className="clock" aria-live="off">
      <span className="clock-date">{day} {clock.simNow.slice(11, 16)}</span>
      <span className="muted">{clock.paused ? 'paused' : fmtRate(clock.effectiveRate)}{clock.cappedBy ? ', polling day' : ''}</span>
    </div>
  );
}

export default function App() {
  const [user, setUser] = useState(null);
  const [checked, setChecked] = useState(false);
  const [message, setMessage] = useState(null);
  const [page, id] = useHash();

  useEffect(() => {
    whenSignedOut(detail => { setUser(null); setMessage(detail || 'Sign in again'); });
    if (!token.get()) { setChecked(true); return; }
    request('/api/auth/me').then(setUser).catch(() => {}).finally(() => setChecked(true));
  }, []);

  if (!checked) return null;
  if (!user) return <main className="content"><Login message={message} onSignedIn={u => { setMessage(null); setUser(u); }} /></main>;

  const ops = user.permissions?.simulator || [];
  const canUpdate = ops.includes('UPDATE');
  const signOut = () => { token.clear(); setUser(null); setMessage(null); };
  const chatSignedOut = detail => { token.clear(); setUser(null); setMessage(detail || 'Sign in again'); };
  const current = PAGES.some(([p]) => p === page) ? page : 'clock';

  let body;
  if (!ops.includes('READ')) {
    body = <div className="card"><h1>No access</h1><p>You don't have the simulator role. An administrator can give you the simulator scope's READ or UPDATE role.</p><p><a href="/">Back to the voter register</a></p></div>;
  } else if (current === 'elections' && id) {
    body = <ForecastPage id={Number(id)} canUpdate={canUpdate} />;
  } else {
    const Page = { clock: ClockPage, workers: WorkersPage, population: PopulationPage, elections: ElectionsPage, voting: VotingPage, exclusions: ExclusionsPage }[current];
    body = <Page canUpdate={canUpdate} />;
  }

  return (
    <>
      <header className="topbar">
        <a className="brand" href="#/clock"><span className="brand-mark" aria-hidden="true">◷</span><span>Simulator</span></a>
        <div className="topbar-end">
          {ops.includes('READ') && <HeaderClock />}
          <a href="/" title="The voter register">Voter register</a>
          <span className="user-name">{user.name}</span>
          <button type="button" onClick={signOut}>Sign out</button>
        </div>
      </header>
      <div className="layout">
        <nav className="sidebar" aria-label="Sections">
          {PAGES.map(([p, label]) => <a key={p} href={`#/${p}`} className={p === current ? 'active' : ''} aria-current={p === current ? 'page' : undefined}>{label}</a>)}
          {!canUpdate && <p className="hint nav-hint">You can look but not change anything.</p>}
        </nav>
        <main className="content">{body}</main>
      </div>
      <Chat user={user} onSignedOut={chatSignedOut} />
    </>
  );
}
