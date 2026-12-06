import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import App from './App.jsx';
import { login } from './auth.js';
import './styles.scss';

const root = createRoot(document.getElementById('root'));
login()
  .then((kc) => root.render(<StrictMode><BrowserRouter><App keycloak={kc} /></BrowserRouter></StrictMode>))
  .catch((e) => root.render(<p style={{ padding: 32 }}>Login failed: {String(e?.message ?? e)}</p>));
