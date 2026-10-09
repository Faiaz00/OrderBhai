alter table users add column password_hash varchar(255);

create unique index users_local_email_unique_idx
    on users(lower(email)) where password_hash is not null;

create table local_auth_sessions (
    token_hash char(64) primary key,
    user_id uuid not null references users(id) on delete cascade,
    expires_at timestamptz not null,
    created_at timestamptz not null default now()
);

create index local_auth_sessions_expiry_idx on local_auth_sessions(expires_at);
