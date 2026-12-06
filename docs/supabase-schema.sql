-- Supabase relay tables for Twilight Bots (mc_events + mc_commands)
-- Run in your Supabase SQL Editor when enabling the Supabase bridge for Wispbyte bots.

create table if not exists public.mc_events (
    id bigserial primary key,
    event_id text not null unique,
    event_type text not null,
    world_id text not null,
    world_name text not null,
    host_type text not null,
    target_bot_id text,
    payload jsonb not null default '{}'::jsonb,
    created_at_ms bigint not null,
    created_at timestamptz not null default now()
);

create index if not exists idx_mc_events_world_created
    on public.mc_events (world_id, created_at desc);

create index if not exists idx_mc_events_target_bot
    on public.mc_events (target_bot_id, created_at desc);

create table if not exists public.mc_commands (
    id bigserial primary key,
    world_id text,
    bot_id text not null,
    action text not null,
    arg text not null default '',
    status text not null default 'pending',
    processed_at_ms bigint,
    created_at timestamptz not null default now()
);

create index if not exists idx_mc_commands_pending_world
    on public.mc_commands (status, world_id, id asc);

-- Security reminder:
-- Enable Row Level Security (RLS) and create scoped policies for your relay role/key
-- rather than distributing a Supabase service_role key inside client mod configs.
