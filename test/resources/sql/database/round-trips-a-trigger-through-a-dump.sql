-- @setup
CREATE TABLE t (id INT);
CREATE TABLE audit (id INT);
CREATE TRIGGER copy_insert AFTER INSERT ON t BEGIN INSERT INTO audit VALUES (NEW.id); END;

-- @insert
INSERT INTO t VALUES (7);

-- @audit
SELECT id FROM audit;
