-- @setup
CREATE TABLE departments (dept_id INT, dept_name TEXT);
INSERT INTO departments VALUES (1, 'eng'), (2, 'ops');
CREATE TABLE employees (name TEXT, dept_id INT);
INSERT INTO employees VALUES ('ann', 1), ('bob', 2), ('cid', 1);

-- @natural
SELECT e.name, d.dept_name FROM employees e NATURAL JOIN departments d ORDER BY e.name;
