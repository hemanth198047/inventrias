-- Lets the server end a session when the password was changed or reset after that session began.
ALTER TABLE app_user ADD COLUMN password_changed_at timestamptz NOT NULL DEFAULT now();
