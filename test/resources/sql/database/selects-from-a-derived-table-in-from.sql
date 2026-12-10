-- @setup
CREATE TABLE users (id INT, name TEXT);
INSERT INTO users VALUES (1, 'ann'), (2, 'bob'), (3, 'cid');

-- @derived
SELECT sub.name FROM (SELECT id, name FROM users WHERE id > 1) sub ORDER BY sub.name;
