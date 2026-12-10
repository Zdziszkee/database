-- @setup
CREATE TABLE t (id INT);

-- @failing
SELECT * FROM missing;
