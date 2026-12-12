# Parser edge cases: comments, conditionals, EOF-terminated records.

hash-threshold 0

onlyif sqlite # trailing comment
skipif mysql
query I
SELECT a FROM t
----
7

statement error
INSERT INTO t VALUES (1)

query IT valuesort mylabel
SELECT a, b FROM t
----
1
x
