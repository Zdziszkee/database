-- @setup
CREATE TABLE items (id INT PRIMARY KEY, qty INT NOT NULL);
INSERT INTO items VALUES (1, 10);

-- @upsert-returning
INSERT INTO items VALUES (1, 3), (2, 5) ON CONFLICT (id) DO UPDATE SET qty = qty + excluded.qty RETURNING id, qty;

-- @skip-returning
INSERT INTO items VALUES (1, 99) ON CONFLICT (id) DO NOTHING RETURNING id;
