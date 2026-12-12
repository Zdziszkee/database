-- @setup
CREATE TABLE users (id INT PRIMARY KEY, name TEXT);
INSERT INTO users VALUES (1, 'ann');
CREATE TABLE orders (id INT PRIMARY KEY, user_id INT REFERENCES users (id));
CREATE INDEX idx_users_name ON users (name);

-- @rename-table
ALTER TABLE users RENAME TO people;

-- @select-from-new-name
SELECT * FROM people;

-- @insert-child-valid
INSERT INTO orders VALUES (11, 1);

-- @insert-child-invalid
INSERT INTO orders VALUES (10, 99);

-- @select-old-name
SELECT * FROM users;
