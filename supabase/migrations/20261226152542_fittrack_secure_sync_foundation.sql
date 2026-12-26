-- FitTrack opt-in wellness sync. Run once in a new Supabase project SQL Editor.
-- No extensions, billing changes, external services, user data or service-role keys.
begin;
create schema fittrack_internal;
revoke all on schema fittrack_internal from public,anon,authenticated;
grant usage on schema fittrack_internal to authenticated;
create table public.fittrack_sync_documents (
    owner_id uuid not null references auth.users(id) on delete cascade,
    collection text not null check (collection in ('local_logs','workout_routines','workout_sessions','habits','habit_checks','habit_amounts','scale_records','tape_records','goals','profile','sync_days')),
    record_id text not null check (length(record_id) between 1 and 200),
    revision bigint not null check (revision > 0),
    deleted boolean not null default false,
    payload jsonb,
    updated_at timestamptz not null default now(),
    primary key (owner_id, collection, record_id),
    check ((deleted and payload is null) or
      (not deleted and payload is not null and jsonb_typeof(payload) = 'object' and octet_length(payload::text) <= 524288))
);
create unique index fittrack_sync_documents_revision on public.fittrack_sync_documents(owner_id,revision);
create table public.fittrack_sync_accounts(
    owner_id uuid primary key references auth.users(id) on delete cascade,
    last_revision bigint not null default 0 check(last_revision >= 0)
);
create table public.fittrack_sync_receipts(
    owner_id uuid not null references auth.users(id) on delete cascade,
    operation_id uuid not null,
    collection text not null,
    record_id text not null,
    base_revision bigint not null,
    deleted boolean not null,
    payload_hash bytea not null,
    applied_revision bigint not null,
    primary key(owner_id,operation_id)
);
alter table public.fittrack_sync_documents enable row level security;
alter table public.fittrack_sync_accounts enable row level security;
alter table public.fittrack_sync_receipts enable row level security;
revoke all on public.fittrack_sync_documents,public.fittrack_sync_accounts,public.fittrack_sync_receipts from anon,authenticated,public;
grant select on public.fittrack_sync_documents to authenticated;
create policy fittrack_documents_read_own on public.fittrack_sync_documents for select to authenticated using ((select auth.uid())=owner_id and not coalesce((select (auth.jwt()->>'is_anonymous')::boolean),false));

-- Monotonic per-owner revision allocated while holding the owner's account row lock.
-- A batch is atomic (including workout session+summary) and conflicts never overwrite.
-- Each successfully applied operation UUID is replay-safe; reuse with other content fails.
create function fittrack_internal.apply_sync(p_ops jsonb)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  uid uuid := auth.uid();
  op jsonb; previous public.fittrack_sync_documents%rowtype;
  receipt public.fittrack_sync_receipts%rowtype;
  oid uuid; coll text; rid text; base bigint; gone boolean; body jsonb;
  rev bigint; output jsonb := '[]'::jsonb;
begin
  if uid is null or coalesce((auth.jwt()->>'is_anonymous')::boolean,false) then raise exception 'Authentication required' using errcode='42501'; end if;
  if p_ops is null or jsonb_typeof(p_ops)<>'array' or jsonb_array_length(p_ops) not between 1 and 100
      or octet_length(p_ops::text)>1048576 then
     raise exception 'Invalid sync batch' using errcode='22023';
  end if;
  insert into public.fittrack_sync_accounts(owner_id) values(uid) on conflict(owner_id) do nothing;
  select last_revision into rev from public.fittrack_sync_accounts where owner_id=uid for update;
  -- Validate all operations against current state before applying any.
  if exists(select 1 from jsonb_array_elements(p_ops) e group by e->>'collection',e->>'record_id' having count(*)>1)
     or exists(select 1 from jsonb_array_elements(p_ops) e group by e->>'operation_id' having count(*)>1) then
     raise exception 'Duplicate target/operation' using errcode='22023';
  end if;
  for op in select value from jsonb_array_elements(p_ops) loop
    oid := (op->>'operation_id')::uuid; coll := op->>'collection'; rid := op->>'record_id';
    base := (op->>'base_revision')::bigint; gone := (op->>'deleted')::boolean;
    body := nullif(op->'payload','null'::jsonb);
    if oid is null or coll is null or coll not in ('local_logs','workout_routines','workout_sessions','habits','habit_checks','habit_amounts','scale_records','tape_records','goals','profile','sync_days')
      or rid is null or length(rid) not between 1 and 200 or base is null or base<0 or gone is null
      or (gone and body is not null) or (not gone and (body is null or jsonb_typeof(body)<>'object' or octet_length(body::text)>524288)) then
       raise exception 'Invalid sync operation' using errcode='22023';
    end if;
    select * into receipt from public.fittrack_sync_receipts where owner_id=uid and operation_id=oid;
    if found then
      if receipt.collection<>coll or receipt.record_id<>rid or receipt.base_revision<>base or
         receipt.deleted<>gone or receipt.payload_hash is distinct from pg_catalog.sha256(pg_catalog.convert_to(coalesce(body::text,'null'),'UTF8')) then
          raise exception 'Operation UUID reused with different content' using errcode='22023';
      end if;
      continue;
    end if;
    select * into previous from public.fittrack_sync_documents where owner_id=uid and collection=coll and record_id=rid;
    if coalesce(previous.revision,0)<>base then
      return jsonb_build_object('status','conflict','collection',coll,'record_id',rid,'server_revision',coalesce(previous.revision,0),
         'deleted',coalesce(previous.deleted,false),'payload',previous.payload);
    end if;
  end loop;
  -- At this point no competing writer for this owner can advance revisions.
  for op in select value from jsonb_array_elements(p_ops) loop
    oid := (op->>'operation_id')::uuid; coll := op->>'collection'; rid := op->>'record_id';
    base := (op->>'base_revision')::bigint; gone := (op->>'deleted')::boolean;
    body := nullif(op->'payload','null'::jsonb);
    select * into receipt from public.fittrack_sync_receipts where owner_id=uid and operation_id=oid;
    if found then
       output := output || jsonb_build_array(jsonb_build_object('operation_id',oid,'revision',receipt.applied_revision));
       continue;
    end if;
    rev := rev+1;
    insert into public.fittrack_sync_documents(owner_id,collection,record_id,revision,deleted,payload)
    values(uid,coll,rid,rev,gone,body)
    on conflict(owner_id,collection,record_id) do update set revision=excluded.revision,deleted=excluded.deleted,payload=excluded.payload,updated_at=now();
    insert into public.fittrack_sync_receipts values(uid,oid,coll,rid,base,gone,pg_catalog.sha256(pg_catalog.convert_to(coalesce(body::text,'null'),'UTF8')),rev);
    output := output || jsonb_build_array(jsonb_build_object('operation_id',oid,'revision',rev));
  end loop;
  update public.fittrack_sync_accounts set last_revision=rev where owner_id=uid;
  return jsonb_build_object('status','applied','receipts',output);
end;
$$;
revoke all on function fittrack_internal.apply_sync(jsonb) from public,anon,authenticated;
grant execute on function fittrack_internal.apply_sync(jsonb) to authenticated;
create function public.fittrack_sync_apply(p_ops jsonb) returns jsonb
language sql security invoker set search_path = ''
as $$ select fittrack_internal.apply_sync(p_ops) $$;
revoke all on function public.fittrack_sync_apply(jsonb) from public,anon,authenticated;
grant execute on function public.fittrack_sync_apply(jsonb) to authenticated;
commit;
