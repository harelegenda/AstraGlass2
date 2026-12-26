-- Run after device_playlists.sql, also on existing installations. Safe to re-run.
begin;

create or replace function public.admin_set_device_key(p_device_id text, p_verifier text)
returns table (playlist_id uuid, revision bigint, updated_at timestamptz)
language plpgsql security definer set search_path = '' as $$
begin
  if p_device_id is null or p_device_id !~ '^([0-9A-F]{2}:){5}[0-9A-F]{2}$'
    or p_verifier is null or p_verifier !~ '^[0-9a-f]{64}$' then
    raise exception 'Invalid input' using errcode = '22023';
  end if;
  -- Same lock as put_device_playlist: correction and uploads cannot race.
  perform pg_advisory_xact_lock(hashtextextended(p_device_id, 0));
  perform 1 from public.device_playlists d where d.device_id = p_device_id for update;
  if not found then
    return;
  end if;
  -- The existing trigger advances revision/time. Repeating the same key is a no-op.
  update public.device_playlists d set device_key_verifier = p_verifier
    where d.device_id = p_device_id and d.device_key_verifier <> p_verifier;
  return query select d.playlist_id, d.revision, d.updated_at
    from public.device_playlists d where d.device_id = p_device_id;
end;
$$;

revoke all on function public.admin_set_device_key(text, text) from public, anon, authenticated;
grant execute on function public.admin_set_device_key(text, text) to service_role;

commit;
