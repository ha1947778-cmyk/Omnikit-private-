'use strict';

const fs = require('fs');
const path = require('path');
const express = require('express');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const Database = require('better-sqlite3');
const admin = require('firebase-admin');

const PORT = Number(process.env.PORT || 8443);
const OWNER_EMAIL = (process.env.OWNER_EMAIL || 'ha1947778@gmail.com').toLowerCase();
const DB_PATH = process.env.SQLITE_DB_PATH || path.join(__dirname, 'data', 'omnikit_analytics.db');
const RETENTION_DAYS = Math.max(30, Number(process.env.RETENTION_DAYS || 365));
const MANIFEST_PATH = process.env.UPDATE_MANIFEST_PATH || path.join(__dirname, 'release-manifest.json');

fs.mkdirSync(path.dirname(DB_PATH), { recursive: true });
const db = new Database(DB_PATH);
db.pragma('journal_mode = WAL');
db.exec(fs.readFileSync(path.join(__dirname, 'schema.sql'), 'utf8'));

if (!admin.apps.length) {
  admin.initializeApp();
}

const app = express();
app.use(helmet());
app.use(express.json({ limit: '16kb' }));

const ingestLimiter = rateLimit({
  windowMs: 60 * 1000,
  max: 60,
  standardHeaders: true,
  legacyHeaders: false
});

const ownerLimiter = rateLimit({
  windowMs: 60 * 1000,
  max: 30,
  standardHeaders: true,
  legacyHeaders: false
});

const ALLOWED_EVENTS = new Set(['session_start', 'heartbeat', 'apk_download', 'tool_use']);
const INSTALL_ID_REGEX = /^[a-zA-Z0-9_-]{8,64}$/;
const EVENT_KEY_REGEX = /^[a-zA-Z0-9_.:-]{8,128}$/;

function pruneExpiredEvents() {
  const cutoffMs = Date.now() - RETENTION_DAYS * 24 * 60 * 60 * 1000;
  db.prepare('DELETE FROM telemetry_events WHERE created_at_ms < ?').run(cutoffMs);
}

setInterval(pruneExpiredEvents, 6 * 60 * 60 * 1000).unref();

async function requireVerifiedOwner(req, res, next) {
  try {
    const header = req.headers.authorization || '';
    if (!header.startsWith('Bearer ')) {
      return res.status(401).json({ error: 'Missing Bearer authentication token.' });
    }
    const idToken = header.slice('Bearer '.length).trim();
    const decoded = await admin.auth().verifyIdToken(idToken, true);
    const email = (decoded.email || '').toLowerCase();
    const isOwnerClaim = decoded.role === 'owner';
    const isVerifiedOwnerEmail = decoded.email_verified === true && email === OWNER_EMAIL;

    if (!isOwnerClaim && !isVerifiedOwnerEmail) {
      return res.status(403).json({ error: 'Forbidden: Owner role required.' });
    }
    req.ownerUser = decoded;
    return next();
  } catch (_err) {
    return res.status(401).json({ error: 'Invalid or expired authentication token.' });
  }
}

app.get('/health', (_req, res) => {
  res.json({ status: 'ok', service: 'omnikit-analytics-backend' });
});

app.post('/api/v1/analytics/events', ingestLimiter, (req, res) => {
  const { installId, eventType, appVersionCode, eventKey } = req.body || {};
  if (typeof installId !== 'string' || !INSTALL_ID_REGEX.test(installId)) {
    return res.status(400).json({ error: 'Invalid installId' });
  }
  if (typeof eventType !== 'string' || !ALLOWED_EVENTS.has(eventType)) {
    return res.status(400).json({ error: 'Unsupported eventType' });
  }
  if (!Number.isInteger(appVersionCode) || appVersionCode < 1 || appVersionCode > 1000000) {
    return res.status(400).json({ error: 'Invalid appVersionCode' });
  }
  const safeKey = typeof eventKey === 'string' && EVENT_KEY_REGEX.test(eventKey)
    ? eventKey
    : `${installId}_${eventType}_${Math.floor(Date.now() / 60000)}`;

  db.prepare(`
    INSERT OR IGNORE INTO telemetry_events (event_key, install_id, event_type, app_version_code, created_at_ms)
    VALUES (?, ?, ?, ?, ?)
  `).run(safeKey, installId, eventType, appVersionCode, Date.now());

  return res.status(202).json({ accepted: true });
});

app.get('/api/v1/owner/analytics', ownerLimiter, requireVerifiedOwner, (req, res) => {
  const days = Math.min(365, Math.max(1, Number(req.query.days || 30)));
  const now = Date.now();
  const cutoff24h = now - 24 * 60 * 60 * 1000;
  const cutoff30d = now - 30 * 24 * 60 * 60 * 1000;
  const cutoffRange = now - days * 24 * 60 * 60 * 1000;

  const active24hRow = db.prepare(`
    SELECT COUNT(DISTINCT install_id) AS cnt
    FROM telemetry_events
    WHERE created_at_ms >= ? AND event_type IN ('session_start', 'heartbeat', 'tool_use')
  `).get(cutoff24h);

  const active30dRow = db.prepare(`
    SELECT COUNT(DISTINCT install_id) AS cnt
    FROM telemetry_events
    WHERE created_at_ms >= ? AND event_type IN ('session_start', 'heartbeat', 'tool_use')
  `).get(cutoff30d);

  const totalInstallsRow = db.prepare(`
    SELECT COUNT(DISTINCT install_id) AS cnt FROM telemetry_events
  `).get();

  const totalApkRow = db.prepare(`
    SELECT COUNT(*) AS cnt FROM telemetry_events WHERE event_type = 'apk_download'
  `).get();

  const mediaRow = db.prepare(`
    SELECT total_media_downloads AS cnt FROM media_download_counters WHERE id = 1
  `).get();

  const dailyRows = db.prepare(`
    SELECT
      strftime('%m-%d', created_at_ms / 1000, 'unixepoch') AS date,
      COUNT(DISTINCT CASE WHEN event_type IN ('session_start', 'heartbeat', 'tool_use') THEN install_id END) AS activeUsers,
      SUM(CASE WHEN event_type = 'apk_download' THEN 1 ELSE 0 END) AS apkDownloads
    FROM telemetry_events
    WHERE created_at_ms >= ?
    GROUP BY date
    ORDER BY date ASC
  `).all(cutoffRange);

  const monthlyRows = db.prepare(`
    SELECT
      strftime('%Y-%m', created_at_ms / 1000, 'unixepoch') AS month,
      COUNT(DISTINCT CASE WHEN event_type IN ('session_start', 'heartbeat', 'tool_use') THEN install_id END) AS activeUsers,
      SUM(CASE WHEN event_type = 'apk_download' THEN 1 ELSE 0 END) AS apkDownloads
    FROM telemetry_events
    GROUP BY month
    ORDER BY month DESC
    LIMIT 12
  `).all();

  return res.json({
    activeUsers24h: Number(active24hRow?.cnt || 0),
    activeUsers30d: Number(active30dRow?.cnt || 0),
    totalInstallations: Number(totalInstallsRow?.cnt || 0),
    totalApkDownloads: Number(totalApkRow?.cnt || 0),
    totalMediaDownloads: Number(mediaRow?.cnt || 0),
    dailyTrend: dailyRows.map((r) => ({
      date: r.date,
      activeUsers: Number(r.activeUsers || 0),
      apkDownloads: Number(r.apkDownloads || 0)
    })),
    monthlyTrend: monthlyRows.map((r) => ({
      month: r.month,
      activeUsers: Number(r.activeUsers || 0),
      apkDownloads: Number(r.apkDownloads || 0)
    })),
    updatedAtIso: new Date(now).toISOString()
  });
});

app.get('/api/v1/updates/manifest.json', (_req, res) => {
  if (!fs.existsSync(MANIFEST_PATH)) {
    return res.status(404).json({ error: 'No release manifest published yet.' });
  }
  res.setHeader('Cache-Control', 'no-store');
  return res.type('application/json').send(fs.readFileSync(MANIFEST_PATH, 'utf8'));
});

app.listen(PORT, () => {
  console.log(`Omnikit analytics backend listening on port ${PORT}`);
});
