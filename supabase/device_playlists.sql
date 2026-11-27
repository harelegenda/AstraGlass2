-- Run once in the Supabase SQL editor. All access is through the Edge Functions.
begin;

create table public.device_playlists (
  device_id text primary key check (device_id ~ '^([0-9A-F]{2}:){5}[0-9A-F]{2}$'),
  device_key_verifier text not null check (device_key_verifier ~ '^[0-9a-f]{64}$'),
  playlist_id uuid not null unique default gen_random_uuid(),
  playlist_type text not null check (playlist_type in ('xtream', 'm3u')),
  playlist_ciphertext text not null,
  encryption_key_version integer not null default 1 check (encryption_key_version = 1),
  revision bigint not null default 1 check (revision between 1 and 9007199254740991),
  enabled boolean not null default true,
  created_at timestamptz not null default clock_timestamp(),
  updated_at timestamptz not null default clock_timestamp()
);

create function public.bump_device_playlist_version()
returns trigger language plpgsql set search_path = '' as $$
begin
  new.revision := old.revision + 1;
  new.updated_at := greatest(clock_timestamp(), old.updated_at + interval '1 microsecond');
  return new;
end;
$$;

create trigger device_playlist_version before update on public.device_playlists
for each row execute function public.bump_device_playlist_version();

-- Shared by all Edge Function instances. Buckets contain only keyed hashes, never device keys/IPs.
create table public.device_playlist_rate_limits (
  bucket text primary key,
  attempts integer not null,
  expires_at timestamptz not null
);
create index device_playlist_rate_limits_expiry on public.device_playlist_rate_limits(expires_at);

create function public.consume_device_playlist_limit(p_bucket text, p_max integer, p_seconds integer)
returns boolean language plpgsql security definer set search_path = '' as $$
declare n integer;
begin
  if p_max < 1 or p_seconds < 1 or length(p_bucket) > 128 then
    raise exception 'Invalid limit';
  end if;
  delete from public.device_playlist_rate_limits
    where expires_at < clock_timestamp() - interval '1 day';
  insert into public.device_playlist_rate_limits(bucket, attempts, expires_at)
  values (p_bucket, 1, clock_timestamp() + make_interval(secs => p_seconds))
  on conflict (bucket) do update set
    attempts = case when device_playlist_rate_limits.expires_at <= clock_timestamp()
      then 1 else least(device_playlist_rate_limits.attempts + 1, p_max + 1) end,
    expires_at = case when device_playlist_rate_limits.expires_at <= clock_timestamp()
      then clock_timestamp() + make_interval(secs => p_seconds) else device_playlist_rate_limits.expires_at end
  returning attempts into n;
  return n <= p_max;
end;
$$;

-- Locks the device row for concurrent uploads. A wrong key can never claim an existing device.
create function public.put_device_playlist(
  p_device_id text, p_verifier text, p_type text, p_ciphertext text, p_enabled boolean
) returns table (playlist_id uuid, revision bigint, updated_at timestamptz)
language plpgsql security definer set search_path = '' as $$
declare existing public.device_playlists%rowtype;
begin
  -- Handles concurrent first registrations as well as subsequent updates.
  perform pg_advisory_xact_lock(hashtextextended(p_device_id, 0));
  select * into existing from public.device_playlists where device_id = p_device_id for update;
  if found then
    if existing.device_key_verifier <> p_verifier then
      raise exception 'Invalid device credentials' using errcode = '28000';
    end if;
    if existing.playlist_type <> p_type then
      -- A new source type is a new playlist identity. The TV keeps the previous local playlist.
      update public.device_playlists d set playlist_id = gen_random_uuid(), playlist_type = p_type,
        playlist_ciphertext = p_ciphertext, enabled = p_enabled where d.device_id = p_device_id;
    else
      update public.device_playlists d set playlist_ciphertext = p_ciphertext,
        enabled = p_enabled where d.device_id = p_device_id;
    end if;
  else
    insert into public.device_playlists(device_id, device_key_verifier, playlist_type, playlist_ciphertext, enabled)
      values(p_device_id, p_verifier, p_type, p_ciphertext, p_enabled);
  end if;
  return query select d.playlist_id, d.revision, d.updated_at
    from public.device_playlists d where d.device_id = p_device_id;
end;
$$;

alter table public.device_playlists enable row level security;
alter table public.device_playlist_rate_limits enable row level security;
revoke all on public.device_playlists, public.device_playlist_rate_limits from public, anon, authenticated;
grant select, insert, update, delete on public.device_playlists, public.device_playlist_rate_limits to service_role;
revoke all on function public.consume_device_playlist_limit(text, integer, integer) from public, anon, authenticated;
revoke all on function public.put_device_playlist(text, text, text, text, boolean) from public, anon, authenticated;
grant execute on function public.consume_device_playlist_limit(text, integer, integer) to service_role;
grant execute on function public.put_device_playlist(text, text, text, text, boolean) to service_role;

commit;
