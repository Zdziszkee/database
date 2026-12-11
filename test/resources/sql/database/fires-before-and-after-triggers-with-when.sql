-- @setup
CREATE TABLE t (id INT, guard TEXT);
CREATE TABLE audit (message TEXT);
CREATE TRIGGER before_insert BEFORE INSERT ON t WHEN NEW.id > 10 BEGIN INSERT INTO audit VALUES ('before'); END;
CREATE TRIGGER after_insert AFTER INSERT ON t WHEN NEW.id > 10 BEGIN INSERT INTO audit VALUES ('after'); END;

-- @insert-below-threshold
INSERT INTO t VALUES (5, 'x');

-- @insert-above-threshold
INSERT INTO t VALUES (20, 'y');

-- @audit
SELECT message FROM audit;
