-- @setup
CREATE TABLE "my table" ("select" INT PRIMARY KEY, "a b" TEXT);
INSERT INTO "my table" ("select", "a b") VALUES (1, 'x');

-- @select-quoted
SELECT "a b" AS "my alias" FROM "my table" WHERE "select" > 0;

-- @create-if-table
CREATE TABLE "if" (id INT);

-- @select-if-table
SELECT * FROM "if";
