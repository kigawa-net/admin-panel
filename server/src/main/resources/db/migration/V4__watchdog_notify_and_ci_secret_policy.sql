-- k8s-system#220: Alertmanager watchdog notification timestamp, single row id = 1.
CREATE TABLE IF NOT EXISTS watchdog_notify (
    id INT PRIMARY KEY,
    last_notified_at TIMESTAMP NULL
);

INSERT IGNORE INTO watchdog_notify (id, last_notified_at) VALUES (1, NULL);

-- CI secret broker per-caller-repository allowlist.
CREATE TABLE IF NOT EXISTS ci_secret_policy (
    caller_repository VARCHAR(255) PRIMARY KEY,
    allowed_secrets TEXT NOT NULL
);
