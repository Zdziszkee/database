-- @setup
CREATE TABLE t (id INT PRIMARY KEY, name TEXT);
CREATE TABLE audit (id INT);

-- @create
CREATE TRIGGER copy_insert AFTER INSERT ON t FOR EACH ROW BEGIN INSERT INTO audit VALUES (NEW.id); END;

-- @duplicate
CREATE TRIGGER copy_insert AFTER INSERT ON t BEGIN SELECT 1; END;

-- @insert
INSERT INTO t VALUES (1, 'a');

-- @audit
SELECT id FROM audit;

-- @drop
DROP TRIGGER copy_insert;

-- @insert-after-drop
INSERT INTO t VALUES (2, 'b');

-- @audit-after-drop
SELECT id FROM audit;

-- @drop-again
DROP TRIGGER copy_insert;
