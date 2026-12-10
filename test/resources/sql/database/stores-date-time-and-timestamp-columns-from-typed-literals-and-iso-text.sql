-- @setup
CREATE TABLE events (id INT, d DATE, t TIME, ts TIMESTAMP);

-- @typed-insert
INSERT INTO events VALUES (1, DATE '2026-01-01', TIME '09:30:00', TIMESTAMP '2026-01-01T09:30:00');

-- @text-insert
INSERT INTO events VALUES (2, '2026-02-02', '10:15:00', '2026-02-02T11:00:00');

-- @select
SELECT * FROM events ORDER BY id;

-- @in-range
SELECT id FROM events WHERE d BETWEEN DATE '2026-01-15' AND DATE '2026-12-31' ORDER BY id;
