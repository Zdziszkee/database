-- @create
CREATE TABLE metrics_probe (id INT PRIMARY KEY, name TEXT);

-- @insert
INSERT INTO metrics_probe VALUES (1, 'alice'), (2, 'bob');

-- @select
SELECT id, name FROM metrics_probe ORDER BY id;

-- @invalid
SELEC oops;
