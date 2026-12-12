-- @setup
CREATE TABLE affected_probe (id INT PRIMARY KEY, done BOOL);
INSERT INTO affected_probe VALUES (1, false), (2, false), (3, true);

-- @update
UPDATE affected_probe SET done = true WHERE done = false;

-- @delete
DELETE FROM affected_probe WHERE id = 3;
