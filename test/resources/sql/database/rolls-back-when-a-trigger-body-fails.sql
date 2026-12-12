-- @setup
CREATE TABLE t (id INT);
CREATE TABLE audit (id INT);
CREATE TRIGGER failing AFTER INSERT ON t BEGIN INSERT INTO audit VALUES ('x'); END;

-- @insert
INSERT INTO t VALUES (1);

-- @select-t
SELECT id FROM t;

-- @select-audit
SELECT id FROM audit;
