-- @arithmetic
SELECT 1 + 1 AS two, 2 * 3 AS six;

-- @in-list
SELECT 1 IN (2, 3), 1 IN (1, 3);

-- @scalar-function
SELECT ABS(-1), UPPER('a'), COALESCE(NULL, 3);

-- @where-true
SELECT 1 WHERE 1 IN (1);

-- @where-false
SELECT 1 WHERE 1 IN (2);
