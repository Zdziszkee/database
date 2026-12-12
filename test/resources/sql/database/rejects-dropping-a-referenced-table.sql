-- @setup
CREATE TABLE parent (id INT PRIMARY KEY);
CREATE TABLE child (parent_id INT REFERENCES parent(id));

-- @drop-table
DROP TABLE parent;

-- @drop-column
ALTER TABLE parent DROP COLUMN id;

-- @drop-child-first
DROP TABLE child; DROP TABLE parent;
