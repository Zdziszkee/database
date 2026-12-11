-- @setup
CREATE TABLE items (id INT PRIMARY KEY, qty INT NOT NULL, name TEXT);
INSERT INTO items VALUES (1, 10, 'pen');

-- @skip-conflict
INSERT INTO items VALUES (1, 99, 'pencil'), (2, 5, 'pad') ON CONFLICT (id) DO NOTHING;

-- @update-conflict
INSERT INTO items VALUES (1, 3, 'marker') ON CONFLICT (id) DO UPDATE SET qty = qty + excluded.qty, name = excluded.name;

-- @update-where-false
INSERT INTO items VALUES (1, 100, 'x') ON CONFLICT (id) DO UPDATE SET qty = excluded.qty WHERE excluded.qty > 1000;

-- @plain-do-nothing
INSERT INTO items VALUES (2, 7, 'glue') ON CONFLICT DO NOTHING;

-- @select-all
SELECT * FROM items ORDER BY id;
