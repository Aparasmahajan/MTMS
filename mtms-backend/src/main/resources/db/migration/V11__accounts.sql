-- One account per email, across organisations.
--
-- Until now a person was a `users` row per organisation: the same email in two organisations was
-- two accounts, with two passwords and possibly two names. From here an ACCOUNT holds what belongs
-- to the person: email, name, password, the super-admin flag and when they last signed in. A
-- `users` row stays what it always was inside an organisation — the person's seat there, with
-- their status in that organisation and any outstanding invitation — and every foreign key that
-- points at a user still points at that row, so nothing else in the schema moves.
--
-- `users.email` and `users.display_name` stay as copies of the account's, kept in step by every
-- write, because a dozen joins read the name from `users` and the (tenant, email) key still
-- stops one email being seated twice in one organisation.

CREATE TABLE accounts (
  id              CHAR(36)     NOT NULL PRIMARY KEY,
  email           VARCHAR(200) NOT NULL,
  display_name    VARCHAR(120) NOT NULL,
  -- Empty until the person first sets a password (by accepting an invitation).
  password_hash   VARCHAR(255) NOT NULL DEFAULT '',
  -- Platform level, above every organisation. Set outside the application; see bootstrap.sql.
  is_super_admin  BOOLEAN      NOT NULL DEFAULT FALSE,
  last_login_at   DATETIME(6)  NULL,
  -- The organisation they were last in, which is where signing in lands them.
  last_tenant_id  CHAR(36)     NULL,
  created_at      DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY accounts_email_idx (email)
) ENGINE=InnoDB;

-- One account per distinct email. Where the same email is in several organisations, the row
-- that signed in most recently gives the name and the password: that is the one the person is
-- using. Production on 2 Dec had 1 organisation and 14 distinct emails, so every row maps
-- one-to-one there.
INSERT INTO accounts (id, email, display_name, password_hash, is_super_admin, last_login_at,
                      last_tenant_id, created_at)
SELECT r.id, r.norm_email, r.display_name, r.password_hash,
       (SELECT MAX(x.is_super_admin) FROM users x WHERE LOWER(TRIM(x.email)) = r.norm_email),
       r.last_login_at, r.tenant_id,
       (SELECT MIN(x.created_at) FROM users x WHERE LOWER(TRIM(x.email)) = r.norm_email)
  FROM (
    SELECT u.*, LOWER(TRIM(u.email)) AS norm_email,
           ROW_NUMBER() OVER (
             PARTITION BY LOWER(TRIM(u.email))
             ORDER BY u.last_login_at IS NULL, u.last_login_at DESC,
                      u.password_hash = '', u.created_at
           ) AS rn
      FROM users u
  ) r
 WHERE r.rn = 1;

ALTER TABLE users ADD COLUMN account_id CHAR(36) NULL AFTER tenant_id;

UPDATE users u
  JOIN accounts a ON a.email = LOWER(TRIM(u.email))
   SET u.account_id = a.id,
       u.email = a.email,
       u.display_name = a.display_name;

-- The person's details now live on the account only.
ALTER TABLE users
  MODIFY account_id CHAR(36) NOT NULL,
  ADD CONSTRAINT users_account_fk FOREIGN KEY (account_id) REFERENCES accounts(id),
  ADD UNIQUE KEY users_account_tenant_idx (account_id, tenant_id),
  DROP COLUMN password_hash,
  DROP COLUMN is_super_admin,
  DROP COLUMN last_login_at;
