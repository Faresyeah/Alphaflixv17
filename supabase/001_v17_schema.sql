-- AlphaFlix v17 cloud schema. Run in Supabase SQL Editor.
create extension if not exists pgcrypto;

create table if not exists public.profiles (
 id uuid primary key default gen_random_uuid(),
 user_id uuid not null references auth.users(id) on delete cascade,
 display_name text not null check (char_length(display_name) between 1 and 40),
 avatar text not null default '🎬',
 is_kids boolean not null default false,
 is_deleted boolean not null default false,
 created_at timestamptz not null default now(),
 updated_at timestamptz not null default now(),
 constraint profiles_id_user_key unique (id, user_id)
);
create table if not exists public.user_preferences (
 user_id uuid primary key references auth.users(id) on delete cascade,
 preferences jsonb not null default '{}'::jsonb,
 updated_at timestamptz not null default now()
);
create table if not exists public.favorites (
 user_id uuid not null references auth.users(id) on delete cascade,
 profile_id uuid references public.profiles(id) on delete cascade,
 content_id text not null,
 content_type text not null default 'unknown',
 title text,
 poster text,
 created_at timestamptz not null default now(),
 updated_at timestamptz not null default now(),
 is_deleted boolean not null default false,
 primary key(user_id, profile_id, content_id),
 constraint favorites_profile_owner_fk foreign key (profile_id, user_id) references public.profiles(id, user_id) on delete cascade
);
create table if not exists public.watch_history (
 user_id uuid not null references auth.users(id) on delete cascade,
 profile_id uuid references public.profiles(id) on delete cascade,
 content_id text not null,
 content_type text not null default 'unknown',
 title text,
 poster text,
 position_ms bigint not null default 0 check(position_ms>=0),
 duration_ms bigint not null default 0 check(duration_ms>=0),
 updated_at timestamptz not null default now(),
 is_deleted boolean not null default false,
 primary key(user_id, profile_id, content_id),
 constraint watch_history_profile_owner_fk foreign key (profile_id, user_id) references public.profiles(id, user_id) on delete cascade
);
create table if not exists public.device_tokens (
 id uuid primary key default gen_random_uuid(),
 user_id uuid not null references auth.users(id) on delete cascade,
 fcm_token text not null unique,
 platform text not null default 'android',
 active boolean not null default true,
 updated_at timestamptz not null default now()
);
create table if not exists public.release_events (
 id text primary key,
 title text not null,
 published_at timestamptz not null default now(),
 created_at timestamptz not null default now(),
 release_payload jsonb not null default '{}'::jsonb,
 notified_at timestamptz,
 attempt_count integer not null default 0 check (attempt_count >= 0),
 next_attempt_at timestamptz not null default now(),
 last_error text
);

create index if not exists idx_profiles_user on public.profiles(user_id, is_deleted, updated_at desc);
create index if not exists idx_watch_history_user_updated on public.watch_history(user_id, updated_at desc);
create index if not exists idx_favorites_user on public.favorites(user_id, profile_id, is_deleted, updated_at desc);
create index if not exists idx_device_tokens_user_active on public.device_tokens(user_id, active);
create index if not exists idx_release_events_pending on public.release_events(next_attempt_at, created_at) where notified_at is null;

alter table public.profiles enable row level security;
alter table public.user_preferences enable row level security;
alter table public.favorites enable row level security;
alter table public.watch_history enable row level security;
alter table public.device_tokens enable row level security;
alter table public.release_events enable row level security;
drop policy if exists "profiles owner" on public.profiles;
create policy "profiles owner" on public.profiles for all using (auth.uid()=user_id) with check(auth.uid()=user_id);
drop policy if exists "preferences owner" on public.user_preferences;
create policy "preferences owner" on public.user_preferences for all using (auth.uid()=user_id) with check(auth.uid()=user_id);
drop policy if exists "favorites owner" on public.favorites;
create policy "favorites owner" on public.favorites for all using (auth.uid()=user_id) with check(auth.uid()=user_id);
drop policy if exists "history owner" on public.watch_history;
create policy "history owner" on public.watch_history for all using (auth.uid()=user_id) with check(auth.uid()=user_id);
drop policy if exists "tokens owner read delete" on public.device_tokens;
create policy "tokens owner read delete" on public.device_tokens for select using(auth.uid()=user_id);
drop policy if exists "tokens owner insert" on public.device_tokens;
create policy "tokens owner insert" on public.device_tokens for insert with check(auth.uid()=user_id);
drop policy if exists "tokens owner update" on public.device_tokens;
create policy "tokens owner update" on public.device_tokens for update using(auth.uid()=user_id) with check(auth.uid()=user_id);
-- release_events is server-only; no client policy. Service-role Worker bypasses RLS.
