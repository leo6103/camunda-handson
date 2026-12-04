// Structured, one JSON object per line: `docker compose logs` stays greppable and a log shipper
// can parse it later without changing the worker.
const LEVELS = { debug: 10, info: 20, warn: 30, error: 40 };
const threshold = LEVELS[(process.env.LOG_LEVEL ?? 'info').toLowerCase()] ?? LEVELS.info;
const pretty = process.env.LOG_FORMAT === 'pretty';

function emit(level, msg, extra) {
  if (LEVELS[level] < threshold) return;
  if (pretty) {
    console[level === 'debug' ? 'log' : level](`${new Date().toISOString()} ${level.toUpperCase().padEnd(5)} ${msg}`, extra ?? '');
    return;
  }
  console[level === 'debug' ? 'log' : level](JSON.stringify({ ts: new Date().toISOString(), level, msg, ...extra }));
}

export const log = {
  debug: (m, e) => emit('debug', m, e),
  info: (m, e) => emit('info', m, e),
  warn: (m, e) => emit('warn', m, e),
  error: (m, e) => emit('error', m, e),
};
