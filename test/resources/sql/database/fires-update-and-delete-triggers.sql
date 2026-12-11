-- @setup
CREATE TABLE t (id INT PRIMARY KEY, name TEXT);
CREATE TABLE audit (message TEXT);
CREATE TRIGGER record_update AFTER UPDATE OF name ON t BEGIN INSERT INTO audit VALUES (OLD.name || '->' || NEW.name); END;
CREATE TRIGGER record_delete AFTER DELETE ON t BEGIN INSERT INTO audit VALUES (OLD.name); END;
INSERT INTO t VALUES (1, 'a');

-- @update-name
UPDATE t SET name = 'b' WHERE id = 1;

-- @update-other-column
UPDATE t SET id = 2 WHERE id = 1;

-- @delete
DELETE FROM t WHERE id = 2;

-- @audit
SELECT message FROM audit;
