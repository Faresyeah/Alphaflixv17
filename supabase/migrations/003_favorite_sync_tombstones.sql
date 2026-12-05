-- Apply after 001_v17_schema.sql and 002_phase7_sync_hardening.sql.
-- Retain deletion tombstones so another device cannot resurrect removed data.
alter table public.profiles
  add column if not exists is_deleted boolean not null default false;

alter table public.favorites
  add column if not exists is_deleted boolean not null default false,
  add column if not exists updated_at timestamptz not null default now();

alter table public.watch_history
  add column if not exists is_deleted boolean not null default false;

create index if not exists idx_favorites_profile_active_updated
  on public.favorites(user_id, profile_id, is_deleted, updated_at desc);
create index if not exists idx_profiles_user_active_updated
  on public.profiles(user_id, is_deleted, updated_at desc);
create index if not exists idx_watch_history_profile_active_updated
  on public.watch_history(user_id, profile_id, is_deleted, updated_at desc);
