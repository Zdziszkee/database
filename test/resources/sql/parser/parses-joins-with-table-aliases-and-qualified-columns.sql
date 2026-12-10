SELECT u.id FROM users AS u INNER JOIN orders o ON u.id = o.user_id;
