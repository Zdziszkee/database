-- @setup
CREATE TABLE t (id INT, v INT);
INSERT INTO t VALUES (1, 95), (2, 50), (3, 10);

-- @searched-case
SELECT id, CASE WHEN v >= 90 THEN 'high' WHEN v >= 40 THEN 'mid' ELSE 'low' END AS grade FROM t ORDER BY id;

-- @simple-case
SELECT id, CASE v WHEN 95 THEN 'top' WHEN 50 THEN 'mid' END AS grade FROM t ORDER BY id;
