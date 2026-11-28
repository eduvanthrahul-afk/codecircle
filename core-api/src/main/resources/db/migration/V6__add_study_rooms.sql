-- Study rooms share the rooms table: same codes, members and live events, but no battle.
ALTER TABLE rooms ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'BATTLE';   -- BATTLE, STUDY
ALTER TABLE rooms ADD COLUMN whiteboard_locked BOOLEAN NOT NULL DEFAULT false;
