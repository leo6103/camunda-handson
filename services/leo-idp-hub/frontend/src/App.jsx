import { Component, createContext, useCallback, useContext, useEffect, useState } from 'react';
import { Routes, Route, Link as RouterLink } from 'react-router-dom';
import { ToastNotification, OverflowMenu, OverflowMenuItem } from '@carbon/react';
import { Switcher as SwitcherIcon, DocumentView } from '@carbon/icons-react';
import { api } from './api.js';
import { logout } from './auth.js';
import Projects from './pages/Projects.jsx';
import ProjectPage from './pages/Project.jsx';

const Ctx = createContext(null);
export const useApp = () => useContext(Ctx);

/** A render error shows a message and a way back instead of a blank page. */
class Boundary extends Component {
  state = { error: null };
  static getDerivedStateFromError(error) { return { error }; }
  render() {
    if (!this.state.error) return this.props.children;
    return (
      <div className="lh-crash">
        <h2>Something went wrong in the page</h2>
        <pre>{String(this.state.error.message ?? this.state.error)}</pre>
        <a href="/">Back to the projects</a>
      </div>
    );
  }
}

/**
 * Top bar in Camunda Hub's shape: logo, breadcrumb (the open project is added by its page), a chip where Hub shows
 * its licence, the Camunda apps and the user menu.
 */
function TopBar({ keycloak, crumb }) {
  const user = keycloak.tokenParsed?.preferred_username ?? '';
  const initials = user.split(/[^A-Za-z0-9]+/).filter(Boolean).map((x) => x[0]).join('').slice(0, 2).toUpperCase() || 'U';
  const Avatar = () => <span className="lh-avatar">{initials}</span>;
  return (
    <header className="lh-top">
      <RouterLink to="/" className="lh-logo" aria-label="Leo IDP Hub">L</RouterLink>
      <nav className="lh-crumbs" aria-label="Breadcrumb">
        <RouterLink to="/">Leo IDP Hub</RouterLink>
        {crumb && <><span className="lh-sep">/</span><span><DocumentView size={16} /> {crumb}</span></>}
      </nav>
      <span className="lh-spacer" />
      <span className="lh-chip">PoC on Camunda 8.10</span>
      <OverflowMenu renderIcon={SwitcherIcon} aria-label="Camunda apps" iconDescription="Camunda apps" flipped size="md">
        <OverflowMenuItem itemText="Camunda Hub" href="https://camunda-hub.leo6103.com" target="_blank" />
        <OverflowMenuItem itemText="Operate" href="https://camunda.leo6103.com/operate" target="_blank" />
        <OverflowMenuItem itemText="Tasklist" href="https://camunda.leo6103.com/tasklist" target="_blank" />
      </OverflowMenu>
      <OverflowMenu renderIcon={Avatar} aria-label={`Signed in as ${user}`} iconDescription={user} flipped size="md">
        <OverflowMenuItem itemText={`Signed in as ${user}`} disabled />
        <OverflowMenuItem itemText="Log out" onClick={logout} hasDivider />
      </OverflowMenu>
    </header>
  );
}

export default function App({ keycloak }) {
  const [me, setMe] = useState(null);
  const [toasts, setToasts] = useState([]);
  const [crumb, setCrumb] = useState(null);

  const notify = useCallback((kind, title, subtitle) => {
    const id = Math.random();
    setToasts((t) => [...t, { id, kind, title, subtitle }]);
    setTimeout(() => setToasts((t) => t.filter((x) => x.id !== id)), kind === 'error' ? 12000 : 5000);
  }, []);

  useEffect(() => { api.get('/me').then(setMe).catch((e) => notify('error', 'Cannot load profile', e.message)); }, [notify]);

  return (
    <Ctx.Provider value={{ me, notify, setCrumb }}>
      <TopBar keycloak={keycloak} crumb={crumb} />
      <main className="lh-content">
        {me?.readOnly && (
          <div className="lh-guest">
            Read-only guest account: you can look around every screen. Changes, extractions and publishing are off.
          </div>
        )}
        <Boundary>
          <Routes>
            <Route path="/" element={<Projects />} />
            <Route path="/projects" element={<Projects />} />
            <Route path="/projects/:id" element={<ProjectPage />} />
            <Route path="/projects/:id/:tab" element={<ProjectPage />} />
          </Routes>
        </Boundary>
      </main>
      <div className="lh-toasts">
        {toasts.map((t) => (
          <ToastNotification key={t.id} kind={t.kind} title={t.title} subtitle={t.subtitle} timeout={0} lowContrast
            onClose={() => { setToasts((x) => x.filter((y) => y.id !== t.id)); return false; }} />
        ))}
      </div>
    </Ctx.Provider>
  );
}
