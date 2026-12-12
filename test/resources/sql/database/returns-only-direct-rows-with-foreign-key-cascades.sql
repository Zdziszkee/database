-- @setup
CREATE TABLE parent (id INT PRIMARY KEY);
CREATE TABLE child (id INT PRIMARY KEY, parent_id INT REFERENCES parent (id) ON DELETE CASCADE ON UPDATE CASCADE);
INSERT INTO parent VALUES (1), (2);
INSERT INTO child VALUES (10, 1), (11, 2);

-- @update-parent-returning
UPDATE parent SET id = 5 WHERE id = 1 RETURNING id;

-- @select-child-after-update
SELECT * FROM child ORDER BY id;

-- @delete-parent-returning
DELETE FROM parent WHERE id = 5 RETURNING id;

-- @select-child-after-delete
SELECT * FROM child ORDER BY id;
