-- SpeedCam GPS molnvalv (v10.51) – kör hela skriptet en gång i
-- Supabase Dashboard → SQL Editor. Skapar privat bucket + metadata-
-- tabell med radnivå-säkerhet (RLS): varje användare når bara sin
-- egen mapp (<user-id>/...) och sina egna metadata-rader.
-- Inga hemligheter i den här filen.

-- 1) Privat bucket för bevisklipp.
insert into storage.buckets (id, name, public)
values ('evidence', 'evidence', false)
on conflict (id) do nothing;

-- 2) Metadata per klipp (namn, storlek, SHA-256, utgång).
create table if not exists public.cloud_clips (
    id bigint generated always as identity primary key,
    user_id uuid not null references auth.users (id) on delete cascade,
    object_path text not null unique,
    file_name text not null,
    mime_type text not null,
    size_bytes bigint not null,
    sha256 text not null,
    uploaded_at_ms bigint not null,
    expires_at_ms bigint not null,
    created_at timestamptz not null default now()
);

alter table public.cloud_clips enable row level security;

drop policy if exists "own clips select" on public.cloud_clips;
create policy "own clips select" on public.cloud_clips
    for select using (auth.uid() = user_id);

drop policy if exists "own clips insert" on public.cloud_clips;
create policy "own clips insert" on public.cloud_clips
    for insert with check (auth.uid() = user_id);

drop policy if exists "own clips update" on public.cloud_clips;
create policy "own clips update" on public.cloud_clips
    for update using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

drop policy if exists "own clips delete" on public.cloud_clips;
create policy "own clips delete" on public.cloud_clips
    for delete using (auth.uid() = user_id);

-- 3) Storage-policies: bara egen mapp i bucketen 'evidence'.
--    Första sökvägsdelen måste vara användarens id.
drop policy if exists "own evidence select" on storage.objects;
create policy "own evidence select" on storage.objects
    for select using (
        bucket_id = 'evidence'
        and (storage.foldername(name))[1] = auth.uid()::text
    );

drop policy if exists "own evidence insert" on storage.objects;
create policy "own evidence insert" on storage.objects
    for insert with check (
        bucket_id = 'evidence'
        and (storage.foldername(name))[1] = auth.uid()::text
    );

drop policy if exists "own evidence update" on storage.objects;
create policy "own evidence update" on storage.objects
    for update using (
        bucket_id = 'evidence'
        and (storage.foldername(name))[1] = auth.uid()::text
    )
    with check (
        bucket_id = 'evidence'
        and (storage.foldername(name))[1] = auth.uid()::text
    );

drop policy if exists "own evidence delete" on storage.objects;
create policy "own evidence delete" on storage.objects
    for delete using (
        bucket_id = 'evidence'
        and (storage.foldername(name))[1] = auth.uid()::text
    );

-- 4) Retention-städning på serversidan (komplement till appens
--    egen städning): metadata-rader vars 90 dagar gått ut.
--    Själva objekten raderas av appen vid synk; vill du ha full
--    serverstädning, schemalägg delete-account-funktionens
--    purge-läge eller Supabase pg_cron (se docs/CLOUD.md).
create or replace function public.purge_expired_cloud_clips()
returns integer
language sql
security definer
set search_path = public
as $$
    with deleted as (
        delete from public.cloud_clips
        where expires_at_ms < (extract(epoch from now()) * 1000)::bigint
        returning 1
    )
    select count(*)::integer from deleted;
$$;

-- Bara servern (service role / pg_cron) får köra städningen – annars
-- kan vilken inloggad användare som helst radera allas utgångna
-- metadata via RPC och lämna objekten föräldralösa i lagringen.
revoke execute on function public.purge_expired_cloud_clips()
    from public, anon, authenticated;
