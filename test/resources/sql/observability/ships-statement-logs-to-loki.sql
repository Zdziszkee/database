-- @create
CREATE TABLE logs_probe (id INT PRIMARY KEY, name TEXT);

-- @insert
INSERT INTO logs_probe VALUES (1, 'alice');

-- @select
SELECT id, name FROM logs_probe;
