import Keycloak from 'keycloak-js';

// Same Keycloak realm as Camunda Hub/Operate: one login for everything.
let keycloak;

export async function login() {
  const cfg = await (await fetch('/api/public/config')).json();
  keycloak = new Keycloak({ url: cfg.keycloakUrl, realm: cfg.realm, clientId: cfg.clientId });
  await keycloak.init({ onLoad: 'login-required', pkceMethod: 'S256', checkLoginIframe: false });
  return keycloak;
}

export async function token() {
  await keycloak.updateToken(30); // refresh when less than 30 s left
  return keycloak.token;
}

export function logout() {
  keycloak.logout({ redirectUri: window.location.origin });
}
