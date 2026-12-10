-- @setup
CREATE TABLE users (id INT, name TEXT);
INSERT INTO users VALUES (1, 'ann'), (2, 'bob');
CREATE TABLE orders (user_id INT, total INT);
INSERT INTO orders VALUES (1, 5), (1, 7), (2, 3);

-- @in-subquery
SELECT name FROM users WHERE id IN (SELECT user_id FROM orders WHERE total > 4) ORDER BY name;

-- @any-comparison
SELECT name FROM users WHERE id = ANY (SELECT user_id FROM orders WHERE total > 4) ORDER BY name;

-- @some-comparison
SELECT name FROM users WHERE id = SOME (SELECT user_id FROM orders WHERE total > 4) ORDER BY name;

-- @all-comparison
SELECT total FROM orders WHERE total > ALL (SELECT total FROM orders o2 WHERE o2.user_id = 2) ORDER BY total;
