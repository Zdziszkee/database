SELECT * FROM a LEFT OUTER JOIN b ON a.id = b.a_id RIGHT JOIN c ON b.id = c.b_id FULL JOIN d ON c.id = d.c_id;
