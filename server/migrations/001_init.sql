-- The server stores routing data and ciphertext only. It never sees message plaintext.

CREATE TABLE accounts (
  id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  username       text NOT NULL UNIQUE,
  email          text NOT NULL UNIQUE,
  email_verified boolean NOT NULL DEFAULT false,
  password_hash  text NOT NULL,
  identity_key   bytea,
  registration_id integer,
  fcm_token      text,
  created_at     timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE invites (
  code       text PRIMARY KEY,
  created_by uuid REFERENCES accounts(id) ON DELETE SET NULL,
  max_uses   integer NOT NULL DEFAULT 1,
  uses       integer NOT NULL DEFAULT 0,
  expires_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE sessions (
  token_hash bytea PRIMARY KEY,
  account_id uuid NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE signed_prekeys (
  account_id uuid PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
  key_id     integer NOT NULL,
  public_key bytea NOT NULL,
  signature  bytea NOT NULL
);

-- Last-resort Kyber prekey for PQXDH.
CREATE TABLE kyber_prekeys (
  account_id uuid PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
  key_id     integer NOT NULL,
  public_key bytea NOT NULL,
  signature  bytea NOT NULL
);

CREATE TABLE one_time_prekeys (
  account_id uuid NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  key_id     integer NOT NULL,
  public_key bytea NOT NULL,
  PRIMARY KEY (account_id, key_id)
);

CREATE TABLE envelopes (
  id           bigserial PRIMARY KEY,
  recipient_id uuid NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  sender_id    uuid NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  body         bytea NOT NULL,
  created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX envelopes_recipient ON envelopes (recipient_id, id);

CREATE TABLE media (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  uploader_id uuid NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  size        bigint NOT NULL,
  created_at  timestamptz NOT NULL DEFAULT now()
);
