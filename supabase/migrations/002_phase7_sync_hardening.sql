-- AlphaFlix Phase 7: profile/favorite sync metadata, ownership constraints and retryable release delivery.
-- Run in Supabase SQL Editor after 001_v17_schema.sql.
alter table public.profiles add column if not exists updated_at timestamptz not null default now();
alter table public.favorites add column if not exists updated_at timestamptz not null default now();
alter table public.release_events add column if not exists release_payload jsonb not null default '{}'::jsonb;
alter table public.release_events add column if not exists notified_at timestamptz;
alter table public.release_events add column if not exists attempt_count integer not null default 0;
alter table public.release_events add column if not exists next_attempt_at timestamptz not null default now();
alter table public.release_events add column if not exists last_error text;

create index if not exists idx_profiles_user_updated on public.profiles(user_id, updated_at desc);
create index if not exists idx_favorites_profile_updated on public.favorites(user_id, profile_id, updated_at desc);
create index if not exists idx_release_events_pending on public.release_events(next_attempt_at, created_at) where notified_at is null;

-- The composite key lets PostgreSQL enforce that a favorite/history row's profile
-- belongs to the same user_id. Stop rather than silently rewrite any legacy data.
do $$
begin
  if not exists (
    select 1 from pg_constraint
    where conname='profiles_id_user_key' and conrelid='public.profiles'::regclass and contype='u'
  ) then
    alter table public.profiles add constraint profiles_id_user_key unique (id, user_id);
  end if;
  if exists (
    select 1 from public.favorites f join public.profiles p on p.id=f.profile_id
    where f.profile_id is not null and f.user_id<>p.user_id
  ) or exists (
    select 1 from public.watch_history h join public.profiles p on p.id=h.profile_id
    where h.profile_id is not null and h.user_id<>p.user_id
  ) then
    raise exception 'Profile ownership migration stopped: favorites/watch_history contain profile_id rows owned by another user; repair those rows before retrying.';
  end if;
  if not exists (
    select 1 from pg_constraint
    where conname='favorites_profile_owner_fk' and conrelid='public.favorites'::regclass
  ) then
    alter table public.favorites add constraint favorites_profile_owner_fk
      foreign key (profile_id, user_id) references public.profiles(id, user_id) on delete cascade;
  end if;
  if not exists (
    select 1 from pg_constraint
    where conname='watch_history_profile_owner_fk' and conrelid='public.watch_history'::regclass
  ) then
    alter table public.watch_history add constraint watch_history_profile_owner_fk
      foreign key (profile_id, user_id) references public.profiles(id, user_id) on delete cascade;
  end if;
end $$;

alter table public.release_events drop constraint if exists release_events_attempt_count_check;
alter table public.release_events add constraint release_events_attempt_count_check check (attempt_count >= 0);

create or replace function public.alphaflix_touch_updated_at()
returns trigger language plpgsql as $$
begin new.updated_at = now(); return new; end;
$$;
drop trigger if exists profiles_touch_updated_at on public.profiles;
create trigger profiles_touch_updated_at before update on public.profiles
for each row execute function public.alphaflix_touch_updated_at();
drop trigger if exists favorites_touch_updated_at on public.favorites;
create trigger favorites_touch_updated_at before update on public.favorites
for each row execute function public.alphaflix_touch_updated_at();

-- A server-side role claim is required before enabling any admin mutation endpoint.
-- Do not grant admin privileges from a client-supplied boolean or profile field.
-- Delivery stays pending until at least one token accepted the push; scheduled runs retry failures.
