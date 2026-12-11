# Pilot sqllogictest corpus for the in-memory engine.
# Expected outcome with engine "database": 12 passed, 3 skipped,
# 1 unsupported, 1 execution error, 1 error mismatch.

statement ok
CREATE TABLE t (a INTEGER PRIMARY KEY, b TEXT, c DECIMAL(10,2))

statement ok
INSERT INTO t VALUES (1, 'one', 1.50), (2, 'two', 2.50), (3, 'three', 3.50)

statement ok
INSERT INTO t VALUES (4, '', NULL)

statement error
INSERT INTO t VALUES (1, 'dup', 9.99)

onlyif sqlite
halt

query I rowsort
SELECT a FROM t WHERE a > 1
----
2
3
4

query T rowsort
SELECT b FROM t WHERE a >= 3
----
(empty)
three

query T nosort
SELECT b FROM t WHERE a = 4
----
(empty)

query R nosort
SELECT c FROM t WHERE a = 1
----
1.500

hash-threshold 2

query I rowsort
SELECT a FROM t WHERE a <= 3
----
3 values hashing to c0710d6b4f15dfa88f600b0e6b624077

query I rowsort same-a
SELECT a FROM t WHERE a <= 2
----
1
2

query I rowsort same-a
SELECT a FROM t WHERE a < 3
----
1
2

query II valuesort
SELECT a, a + 10 FROM t WHERE a <= 2
----
1
11
12
2

statement ok
CREATE TABLE u (x BLOB)

onlyif sqlite
query I nosort
SELECT 999 FROM t WHERE a = 1
----
999

skipif database
query I nosort
SELECT a FROM t WHERE a = 1
----
12345

statement error
INSERT INTO t VALUES (5, 'five', 5.00)

query I nosort
SELECT a FROM missing
----
1

onlyif database
halt

query I nosort
SELECT a FROM t WHERE a = 424242
----
999
