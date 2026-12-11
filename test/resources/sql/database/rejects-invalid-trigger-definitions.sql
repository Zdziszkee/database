-- @setup
CREATE TABLE t (id INT);

-- @unknown-table
CREATE TRIGGER trg AFTER INSERT ON missing BEGIN SELECT 1; END;

-- @unknown-update-column
CREATE TRIGGER trg AFTER UPDATE OF missing ON t BEGIN SELECT 1; END;

-- @unknown-when-column
CREATE TRIGGER trg AFTER INSERT ON t WHEN NEW.missing > 0 BEGIN SELECT 1; END;
