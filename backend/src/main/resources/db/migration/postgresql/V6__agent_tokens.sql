-- Agent tokens are managed from the console (Agents page) instead of DRELV_AGENT_TOKENS.
-- Only a SHA-256 hash of each token is kept: the secret is shown once, when the token is created.
create table if not exists agent_token (
    id varchar(36) not null primary key,
    name varchar(120) not null,
    token_hash varchar(64) not null,
    prefix varchar(16),
    enabled boolean not null,
    created_at timestamp(6) with time zone,
    created_by varchar(255),
    last_used_at timestamp(6) with time zone,
    constraint uk_agent_token_hash unique (token_hash));
