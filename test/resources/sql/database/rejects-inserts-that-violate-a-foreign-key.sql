-- @setup
CREATE TABLE users (id INT PRIMARY KEY, name TEXT);
INSERT INTO users VALUES (1, 'ann');
CREATE TABLE orders (id INT PRIMARY KEY, user_id INT REFERENCES users (id));
INSERT INTO orders VALUES (11, 1);

-- @invalid
INSERT INTO orders VALUES (10, 99);
