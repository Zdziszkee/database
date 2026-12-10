-- @setup
CREATE TABLE departments (dept_id INT, dept_name TEXT);
INSERT INTO departments VALUES (1, 'eng'), (2, 'ops'), (3, 'sales');
CREATE TABLE employees (name TEXT, dept_id INT);
INSERT INTO employees VALUES ('ann', 1), ('bob', 2);

-- @exists
SELECT d.dept_name FROM departments d WHERE EXISTS (SELECT 1 FROM employees e WHERE e.dept_id = d.dept_id) ORDER BY d.dept_name;

-- @not-exists
SELECT d.dept_name FROM departments d WHERE NOT EXISTS (SELECT 1 FROM employees e WHERE e.dept_id = d.dept_id) ORDER BY d.dept_name;
