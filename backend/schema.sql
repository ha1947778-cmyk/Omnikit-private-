-- Omnikit Pseudonymous Analytics SQL Schema (SQLite / PostgreSQL compatible concepts)

CREATE TABLE IF NOT EXISTS telemetry_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_key TEXT NOT NULL UNIQUE,
    install_id TEXT NOT NULL,
    event_type TEXT NOT NULL CHECK (event_type IN ('session_start', 'heartbeat', 'apk_download', 'tool_use')),
    app_version_code INTEGER NOT NULL,
    created_at_ms INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_telemetry_created_at ON telemetry_events (created_at_ms);
CREATE INDEX IF NOT EXISTS idx_telemetry_install_id ON telemetry_events (install_id);
CREATE INDEX IF NOT EXISTS idx_telemetry_event_type ON telemetry_events (event_type);

CREATE TABLE IF NOT EXISTS media_download_counters (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    total_media_downloads INTEGER NOT NULL DEFAULT 0,
    updated_at_ms INTEGER NOT NULL
);

INSERT OR IGNORE INTO media_download_counters (id, total_media_downloads, updated_at_ms)
VALUES (1, 0, 0);
