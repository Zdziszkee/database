-- @aggregates
SELECT COUNT(*), COUNT(1), SUM(2), MIN(3), MAX(4);

-- @filtered-aggregate
SELECT COUNT(*), SUM(1) WHERE FALSE;

-- @grouped
SELECT 1 AS one GROUP BY 1 HAVING COUNT(*) = 1;

-- @having-false
SELECT COUNT(*) HAVING COUNT(*) > 1;
