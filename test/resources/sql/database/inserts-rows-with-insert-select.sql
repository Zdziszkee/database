-- @setup
CREATE TABLE src (id INT, name TEXT);
INSERT INTO src VALUES (1, 'a'), (2, 'b'), (3, 'c');
CREATE TABLE dst (id INT, name TEXT);

-- @insert-select
INSERT INTO dst SELECT id, name FROM src WHERE id > 1;

-- @insert-select-columns
INSERT INTO dst (id, name) SELECT id + 10, name FROM src WHERE id = 1;

-- @select-target
SELECT * FROM dst ORDER BY id;
