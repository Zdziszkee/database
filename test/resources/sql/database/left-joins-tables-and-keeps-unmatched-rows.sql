-- @setup
CREATE TABLE users (id INT, name TEXT);
INSERT INTO users VALUES (1, 'ann'), (2, 'bob'), (3, 'cid');
CREATE TABLE orders (id INT, user_id INT, total INT);
INSERT INTO orders VALUES (10, 1, 5), (11, 1, 7);

-- @left-join
SELECT u.name, o.total FROM users u LEFT JOIN orders o ON u.id = o.user_id ORDER BY u.id, o.total;

-- @left-outer-join
SELECT u.name FROM users u LEFT OUTER JOIN orders o ON u.id = o.user_id WHERE o.id IS NULL ORDER BY u.name;
