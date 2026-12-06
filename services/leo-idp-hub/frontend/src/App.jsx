import { createContext, useCallback, useContext, useEffect, useState } from 'react';
import { Routes, Route, useNavigate } from 'react-router-dom';
import {
  Header, HeaderName, HeaderGlobalBar, HeaderGlobalAction, SkipToContent, Content, Tag,
  ToastNotification, HeaderPanel, Switcher, SwitcherItem, SwitcherDivider,
} from '@carbon/react';
import { Logout, Switcher as SwitcherIcon } from '@carbon/icons-react';
import { api } from './api.js';
import { logout } from './auth.js';
import Projects from './pages/Projects.jsx';
import ProjectPage from './pages/Project.jsx';

const Ctx = createContext(null);
export const useApp = () => useContext(Ctx);

export default function App({ keycloak }) {
  const [me, setMe] = useState(null);
  const [toasts, setToasts] = useState([]);
  const [switcher, setSwitcher] = useState(false);
  const navigate = useNavigate();

  const notify = useCallback((kind, title, subtitle) => {
    const id = Math.random();
    setToasts((t) => [...t, { id, kind, title, subtitle }]);
    setTimeout(() => setToasts((t) => t.filter((x) => x.id !== id)), kind === 'error' ? 12000 : 5000);
  }, []);

  useEffect(() => { api.get('/me').then(setMe).catch((e) => notify('error', 'Cannot load profile', e.message)); }, [notify]);

  return (
    <Ctx.Provider value={{ me, notify }}>
      <Header aria-label="Leo IDP Hub">
        <SkipToContent />
        <HeaderName href="/" prefix="Leo" onClick={(e) => { e.preventDefault(); navigate('/'); }}>IDP Hub</HeaderName>
        <Tag size="sm" type="purple" className="lh-header-tag">PoC on Camunda 8.10</Tag>
        <HeaderGlobalBar>
          <span className="lh-user">{keycloak.tokenParsed?.preferred_username}</span>
          <HeaderGlobalAction aria-label="Camunda apps" isActive={switcher} onClick={() => setSwitcher((s) => !s)}>
            <SwitcherIcon size={20} />
          </HeaderGlobalAction>
          <HeaderGlobalAction aria-label="Log out" tooltipAlignment="end" onClick={logout}>
            <Logout size={20} />
          </HeaderGlobalAction>
        </HeaderGlobalBar>
        <HeaderPanel expanded={switcher} onHeaderPanelFocus={() => {}}>
          <Switcher aria-label="Camunda apps">
            <SwitcherItem aria-label="Camunda Hub" href="https://camunda-hub.leo6103.com" target="_blank">Camunda Hub</SwitcherItem>
            <SwitcherItem aria-label="Operate" href="https://camunda.leo6103.com/operate" target="_blank">Operate</SwitcherItem>
            <SwitcherItem aria-label="Tasklist" href="https://camunda.leo6103.com/tasklist" target="_blank">Tasklist</SwitcherItem>
            <SwitcherDivider />
            <SwitcherItem aria-label="Leo IDP Hub" href="/" isSelected>Leo IDP Hub</SwitcherItem>
          </Switcher>
        </HeaderPanel>
      </Header>
      <Content className="lh-content">
        <Routes>
          <Route path="/" element={<Projects />} />
          <Route path="/projects/:id" element={<ProjectPage />} />
          <Route path="/projects/:id/:tab" element={<ProjectPage />} />
        </Routes>
      </Content>
      <div className="lh-toasts">
        {toasts.map((t) => (
          <ToastNotification key={t.id} kind={t.kind} title={t.title} subtitle={t.subtitle} timeout={0} lowContrast
            onClose={() => { setToasts((x) => x.filter((y) => y.id !== t.id)); return false; }} />
        ))}
      </div>
    </Ctx.Provider>
  );
}
