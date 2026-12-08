-- =====================================================================
--  페리 그림 응모 (손그림 업로드 → 태블릿 플로팅 · 응모 · 추첨)
--  Supabase → SQL Editor 에 이 파일 전체를 붙여 넣고 RUN 하세요.
--  여러 번 실행해도 안전합니다 (기존 xmas_* 게임 테이블/함수는 건드리지 않음).
-- =====================================================================

-- 매장별 설정 (store = 매장 이름표: QR 주소의 s= 값. 관제 매장코드와는 별개)
create table if not exists public.draw_stores (
  store       text primary key check (store ~ '^[a-z0-9_-]{2,30}$'),
  config      jsonb not null default '{}'::jsonb,
  updated_at  timestamptz not null default now()
);

-- 올라온 그림 (응모 + 띄우기만)
create table if not exists public.draw_entries (
  id           bigserial primary key,
  store        text not null references public.draw_stores(store) on delete cascade,
  table_no     text,
  kind         text not null check (kind in ('float', 'entry')),
  image        text not null,                  -- data:image/png;base64,...  (누끼 딴 그림)
  phone        text,                           -- 응모만 (숫자만)
  consent_at   timestamptz,                    -- 개인정보 수집·이용 동의 시각
  created_at   timestamptz not null default now(),
  float_until  timestamptz not null,
  hidden       boolean not null default false, -- 허브에서 '화면에서 내리기'
  prize_rank   text,                           -- grand / gold / silver / bronze
  prize        text,                           -- 경품 이름 (추첨 시점에 기록)
  drawn_at     timestamptz
);
create index if not exists draw_entries_store_created on public.draw_entries (store, created_at desc);
create index if not exists draw_entries_store_float   on public.draw_entries (store, float_until);

-- 테이블 태블릿 (접속 상태, 관제에서 숨기기/띄우기)
create table if not exists public.draw_tables (
  store      text not null references public.draw_stores(store) on delete cascade,
  table_no   text not null,
  hidden     boolean not null default false,
  last_seen  timestamptz,
  snap_req   timestamptz,   -- 관제가 스크린샷을 요청한 시각
  snap_at    timestamptz,   -- 태블릿이 캡처를 올린 시각
  snap_image text,          -- 캡처 (data:image/...;base64)
  primary key (store, table_no)
);
alter table public.draw_tables add column if not exists snap_req timestamptz;
alter table public.draw_tables add column if not exists snap_at timestamptz;
alter table public.draw_tables add column if not exists snap_image text;
alter table public.draw_tables add column if not exists snaps jsonb;  -- 99(테스트) 다중 기기 캡처 누적

-- (선택) 허브 관리자 이메일 허용 목록. 비어 있으면 Supabase 로그인한 계정은 모두 관리 가능.
create table if not exists public.draw_admins (email text primary key);

alter table public.draw_stores  enable row level security;
alter table public.draw_entries enable row level security;
alter table public.draw_admins  enable row level security;
alter table public.draw_tables  enable row level security;
-- 정책(policy)을 만들지 않으므로 테이블 직접 접근은 막히고, 아래 함수로만 읽고 씁니다.

-- ---------------------------------------------------------------------
-- 기본 설정값
-- ---------------------------------------------------------------------
create or replace function public.draw_default_config() returns jsonb
language sql immutable as $$
  select jsonb_build_object(
    'enabled', true,
    'title', '우리 아이 그림 자랑하기',
    'float_minutes', 20,
    'round_start', to_char(now() at time zone 'Asia/Seoul', 'YYYY-MM-DD'),
    'draw_date', to_char((now() at time zone 'Asia/Seoul') + interval '14 days', 'YYYY-MM-DD'),
    'max_per_phone', 3,
    'bubbles', jsonb_build_array('Hi', '안녕', '고마워'),
    'size', 'normal',
    'retention_days', 90,
    'prizes', jsonb_build_array(
      jsonb_build_object('rank','grand', 'label','대상', 'prize','1만원 할인권', 'count',1),
      jsonb_build_object('rank','gold',  'label','금상', 'prize','치즈볼',       'count',2),
      jsonb_build_object('rank','silver','label','은상', 'prize','감자튀김',     'count',3),
      jsonb_build_object('rank','bronze','label','동상', 'prize','캔음료 1개',   'count',5)
    ),
    'menus', jsonb_build_array('1만원 할인권','치즈볼','콘샐러드','감자튀김','치킨무','캔음료 1개','콜라 1.25L')
  );
$$;

create or replace function public.draw_cfg(p_store text) returns jsonb
language sql stable security definer set search_path = public as $$
  select public.draw_default_config() || coalesce((select config from public.draw_stores where store = p_store), '{}'::jsonb);
$$;

-- 관리자 확인
create or replace function public.draw_is_admin() returns boolean
language plpgsql stable security definer set search_path = public as $$
declare v_email text;
begin
  if auth.uid() is null then return false; end if;
  if not exists (select 1 from public.draw_admins) then return true; end if;
  v_email := lower(coalesce(auth.jwt() ->> 'email', ''));
  return exists (select 1 from public.draw_admins where lower(email) = v_email);
end $$;

create or replace function public.draw_need_admin() returns void
language plpgsql stable security definer set search_path = public as $$
begin
  if not public.draw_is_admin() then raise exception 'login_required' using errcode = '42501'; end if;
end $$;

-- =====================================================================
--  고객(부모님 휴대폰) — 로그인 없이 호출
-- =====================================================================

-- 매장 안내 정보 (추첨일, 경품, 떠다니는 시간)
create or replace function public.draw_info(p_store text) returns jsonb
language plpgsql stable security definer set search_path = public as $$
declare c jsonb;
begin
  if not exists (select 1 from public.draw_stores where store = p_store) then
    return jsonb_build_object('ok', false, 'err', 'no_store');
  end if;
  c := public.draw_cfg(p_store);
  return jsonb_build_object('ok', true,
    'enabled', coalesce((c->>'enabled')::boolean, true),
    'title', c->'title', 'draw_date', c->'draw_date', 'float_minutes', c->'float_minutes',
    'prizes', (select coalesce(jsonb_agg(jsonb_build_object('label', p->'label', 'prize', p->'prize', 'count', p->'count')), '[]'::jsonb)
               from jsonb_array_elements(c->'prizes') p where coalesce((p->>'count')::int, 0) > 0));
end $$;

-- 그림 올리기: p_kind = 'float'(띄우기만) | 'entry'(응모하기 — 응모해도 똑같이 떠다님)
create or replace function public.draw_submit(
  p_store text, p_table text, p_kind text, p_image text,
  p_phone text default null, p_consent boolean default false
) returns jsonb
language plpgsql volatile security definer set search_path = public as $$
declare
  c jsonb; v_phone text; v_min int; v_id bigint; v_until timestamptz; v_start date; v_cnt int;
begin
  if not exists (select 1 from public.draw_stores where store = p_store) then
    return jsonb_build_object('ok', false, 'err', 'no_store');
  end if;
  c := public.draw_cfg(p_store);
  if not coalesce((c->>'enabled')::boolean, true) then return jsonb_build_object('ok', false, 'err', 'closed'); end if;
  if p_kind not in ('float', 'entry') then return jsonb_build_object('ok', false, 'err', 'kind'); end if;
  if p_image is null or p_image !~ '^data:image/(png|webp|jpeg);base64,' or length(p_image) > 900000 then
    return jsonb_build_object('ok', false, 'err', 'image');
  end if;

  -- 과다 업로드 방지
  select count(*) into v_cnt from public.draw_entries where store = p_store and created_at > now() - interval '1 minute';
  if v_cnt >= 30 then return jsonb_build_object('ok', false, 'err', 'busy'); end if;
  select count(*) into v_cnt from public.draw_entries
   where store = p_store and table_no is not distinct from left(p_table, 10) and created_at > now() - interval '1 minute';
  if v_cnt >= 4 then return jsonb_build_object('ok', false, 'err', 'busy'); end if;

  if p_kind = 'entry' then
    v_phone := regexp_replace(coalesce(p_phone, ''), '\D', '', 'g');
    if v_phone !~ '^01[016789][0-9]{7,8}$' then return jsonb_build_object('ok', false, 'err', 'phone'); end if;
    if not coalesce(p_consent, false) then return jsonb_build_object('ok', false, 'err', 'consent'); end if;
    v_start := coalesce((c->>'round_start')::date, '2000-01-01'::date);
    select count(*) into v_cnt from public.draw_entries
     where store = p_store and kind = 'entry' and phone = v_phone and created_at >= (v_start::timestamp at time zone 'Asia/Seoul');
    if v_cnt >= greatest(coalesce((c->>'max_per_phone')::int, 3), 1) then
      return jsonb_build_object('ok', false, 'err', 'dup', 'max', c->'max_per_phone');
    end if;
  end if;

  v_min := least(greatest(coalesce((c->>'float_minutes')::int, 20), 1), 180);
  v_until := now() + make_interval(mins => v_min);
  insert into public.draw_entries (store, table_no, kind, image, phone, consent_at, float_until)
  values (p_store, nullif(left(coalesce(p_table, ''), 10), ''), p_kind, p_image,
          case when p_kind = 'entry' then v_phone end,
          case when p_kind = 'entry' then now() end, v_until)
  returning id into v_id;

  return jsonb_build_object('ok', true, 'id', v_id, 'float_until', v_until,
                            'float_minutes', v_min, 'draw_date', c->'draw_date');
end $$;

-- 태블릿이 요청받은 스크린샷을 올림 (최근 2분 안에 요청된 경우만, 로그인 불필요)
drop function if exists public.draw_snap_put(text, text, text);
create or replace function public.draw_snap_put(p_store text, p_table text, p_image text, p_device text default null) returns jsonb
language plpgsql volatile security definer set search_path = public as $$
declare v_tbl text := left(coalesce(p_table, ''), 10);
begin
  if p_image is null or p_image !~ '^data:image/(png|webp|jpeg);base64,' or length(p_image) > 1800000 then
    return jsonb_build_object('ok', false, 'err', 'image');
  end if;
  if v_tbl = '99' then
    -- 테스트 테이블: 요청 1건에 여러 기기가 각각 올림. 덮어쓰지 않고 누적(최근 20장 유지). snap_req는 2분 창 동안 유지.
    update public.draw_tables
       set snaps = (case when jsonb_array_length(coalesce(snaps, '[]'::jsonb)) >= 20
                         then coalesce(snaps, '[]'::jsonb) - 0 else coalesce(snaps, '[]'::jsonb) end)
                   || jsonb_build_array(jsonb_build_object(
                        't', to_char(now() at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'),
                        'd', left(coalesce(p_device, ''), 12), 'img', p_image)),
           snap_at = now()
     where store = p_store and table_no = '99'
       and snap_req is not null and snap_req > now() - interval '2 minutes';
    if not found then return jsonb_build_object('ok', false, 'err', 'no_request'); end if;
    return jsonb_build_object('ok', true, 'multi', true);
  end if;
  update public.draw_tables set snap_image = p_image, snap_at = now(), snap_req = null
   where store = p_store and table_no = v_tbl
     and snap_req is not null and snap_req > now() - interval '2 minutes';
  if not found then return jsonb_build_object('ok', false, 'err', 'no_request'); end if;
  return jsonb_build_object('ok', true);
end $$;

-- =====================================================================
--  태블릿 플로팅 화면 — 지금 떠 있어야 할 그림 목록
--  p_have: 태블릿이 이미 가지고 있는 그림 id (이미지는 새 것만 내려받음)
-- =====================================================================
drop function if exists public.draw_feed(text, bigint[]);
--  p_table: 이 태블릿의 테이블 번호. 비우면(null) 매장 전체 그림.
--  테이블 번호가 있으면 접속 기록을 남기고, 관제에서 그 테이블을 '숨기기' 했으면 빈 목록 + paused=true.
create or replace function public.draw_feed(p_store text, p_have bigint[] default '{}', p_table text default null) returns jsonb
language plpgsql volatile security definer set search_path = public as $$
declare c jsonb; v_tbl text := nullif(left(coalesce(p_table, ''), 10), ''); v_hidden boolean := false;
begin
  c := public.draw_cfg(p_store);
  if v_tbl is not null and exists (select 1 from public.draw_stores where store = p_store) then
    insert into public.draw_tables (store, table_no, last_seen) values (p_store, v_tbl, now())
    on conflict (store, table_no) do update set last_seen = now()
      where draw_tables.last_seen is null or draw_tables.last_seen < now() - interval '10 seconds';
    select hidden into v_hidden from public.draw_tables where store = p_store and table_no = v_tbl;
  end if;
  if coalesce(v_hidden, false) then
    return jsonb_build_object('now', now(), 'paused', true, 'active', '[]'::jsonb, 'items', '[]'::jsonb,
      'snap', (select snap_req from public.draw_tables where store = p_store and table_no = v_tbl),
      'cfg', jsonb_build_object('draw_date', c->'draw_date', 'bubbles', c->'bubbles', 'size', c->'size'));
  end if;
  return jsonb_build_object(
    'now', now(), 'paused', false,
    'snap', case when v_tbl is null then null else (select snap_req from public.draw_tables where store = p_store and table_no = v_tbl) end,
    'cfg', jsonb_build_object('draw_date', c->'draw_date', 'bubbles', c->'bubbles', 'size', c->'size'),
    'active', (select coalesce(jsonb_agg(id order by id), '[]'::jsonb) from public.draw_entries
                where store = p_store and not hidden and float_until > now()
                  and (v_tbl is null or table_no = v_tbl)),
    'items', (select coalesce(jsonb_agg(jsonb_build_object('id', id, 'table_no', table_no, 'kind', kind,
                         'image', image, 'float_until', float_until, 'created_at', created_at) order by id), '[]'::jsonb)
              from (select * from public.draw_entries
                     where store = p_store and not hidden and float_until > now()
                       and (v_tbl is null or table_no = v_tbl)
                       and not (id = any(coalesce(p_have, '{}')))
                     order by id desc limit 12) x)
  );
end $$;

-- =====================================================================
--  허브(관리자) — 관제앱과 같은 Supabase 계정으로 로그인 후 호출
-- =====================================================================
create or replace function public.draw_admin_get(p_store text) returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  return jsonb_build_object('exists', exists (select 1 from public.draw_stores where store = p_store),
                            'config', public.draw_cfg(p_store));
end $$;

create or replace function public.draw_admin_set(p_store text, p_config jsonb) returns jsonb
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  insert into public.draw_stores (store, config, updated_at) values (p_store, coalesce(p_config, '{}'::jsonb), now())
  on conflict (store) do update set config = excluded.config, updated_at = now();
  return public.draw_cfg(p_store);
end $$;

-- 응모/업로드 목록 (p_with_image=false 면 그림 빼고 가볍게)
create or replace function public.draw_admin_entries(
  p_store text, p_from timestamptz default null, p_to timestamptz default null,
  p_kind text default null, p_with_image boolean default true, p_limit int default 300
) returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  return (select coalesce(jsonb_agg(jsonb_build_object(
            'id', id, 'table_no', table_no, 'kind', kind, 'phone', phone, 'created_at', created_at,
            'float_until', float_until, 'hidden', hidden, 'prize_rank', prize_rank, 'prize', prize, 'drawn_at', drawn_at,
            'image', case when p_with_image then image end) order by id desc), '[]'::jsonb)
          from (select * from public.draw_entries
                 where store = p_store
                   and (p_from is null or created_at >= p_from)
                   and (p_to is null or created_at < p_to)
                   and (p_kind is null or kind = p_kind)
                 order by id desc limit least(greatest(coalesce(p_limit, 300), 1), 2000)) x);
end $$;

-- 화면에서 내리기 / 다시 띄우기
create or replace function public.draw_admin_float(p_id bigint, p_show boolean, p_minutes int default null) returns void
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  if p_show then
    update public.draw_entries set hidden = false,
      float_until = now() + make_interval(mins => least(greatest(coalesce(p_minutes, 20), 1), 180))
     where id = p_id;
  else
    update public.draw_entries set hidden = true where id = p_id;
  end if;
end $$;

create or replace function public.draw_admin_delete(p_id bigint) returns void
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  delete from public.draw_entries where id = p_id;
end $$;

-- 추첨: 이번 회차(round_start ~ draw_date) 응모 중에서 등수별로 무작위 선택.
--       같은 번호는 한 번만 당첨. 이미 당첨된 응모는 다시 뽑지 않음(추가 추첨 가능).
create or replace function public.draw_admin_draw(p_store text) returns jsonb
language plpgsql volatile security definer set search_path = public as $$
declare
  c jsonb; p jsonb; v_start timestamptz; v_end timestamptz; v_cnt int; v_have int; v_need int;
begin
  perform public.draw_need_admin();
  c := public.draw_cfg(p_store);
  v_start := (coalesce((c->>'round_start')::date, '2000-01-01'::date))::timestamp at time zone 'Asia/Seoul';
  v_end := ((c->>'draw_date')::date + 1)::timestamp at time zone 'Asia/Seoul';
  for p in select * from jsonb_array_elements(c->'prizes') loop
    v_cnt := coalesce((p->>'count')::int, 0);
    select count(*) into v_have from public.draw_entries
     where store = p_store and prize_rank = p->>'rank' and created_at >= v_start and created_at < v_end;
    v_need := v_cnt - v_have;
    continue when v_need <= 0;
    update public.draw_entries set prize_rank = p->>'rank', prize = p->>'prize', drawn_at = now()
     where id in (
       select id from (
         select distinct on (e.phone) e.id from public.draw_entries e
          where e.store = p_store and e.kind = 'entry' and e.phone is not null
            and e.created_at >= v_start and e.created_at < v_end
            and not exists (select 1 from public.draw_entries w
                             where w.store = p_store and w.phone = e.phone and w.prize_rank is not null
                               and w.created_at >= v_start and w.created_at < v_end)
          order by e.phone, random()) cand
       order by random() limit v_need);
  end loop;
  return public.draw_admin_entries(p_store, v_start, v_end, 'entry', false, 2000);
end $$;

-- 당첨 취소(다시 뽑을 수 있게)
create or replace function public.draw_admin_unprize(p_id bigint) returns void
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  update public.draw_entries set prize_rank = null, prize = null, drawn_at = null where id = p_id;
end $$;

-- 보관기간 지난 응모의 전화번호·그림 정리 (허브가 하루 한 번 호출)
create or replace function public.draw_admin_purge(p_store text) returns jsonb
language plpgsql volatile security definer set search_path = public as $$
declare d int; n int;
begin
  perform public.draw_need_admin();
  d := greatest(coalesce((public.draw_cfg(p_store)->>'retention_days')::int, 90), 7);
  delete from public.draw_entries where store = p_store and kind = 'float' and created_at < now() - interval '2 days';
  delete from public.draw_entries where store = p_store and created_at < now() - make_interval(days => d);
  get diagnostics n = row_count;
  return jsonb_build_object('deleted', n, 'days', d);
end $$;

-- 테이블 목록 (접속 상태, 지금 떠 있는 그림 수)
create or replace function public.draw_admin_tables(p_store text) returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  return (select coalesce(jsonb_agg(jsonb_build_object('table_no', t.table_no, 'hidden', t.hidden, 'last_seen', t.last_seen,
            'live', (select count(*) from public.draw_entries e where e.store = p_store and e.table_no = t.table_no
                       and not e.hidden and e.float_until > now()))
          order by case when t.table_no ~ '^[0-9]+$' then lpad(t.table_no, 10, '0') else t.table_no end), '[]'::jsonb)
          from public.draw_tables t where t.store = p_store);
end $$;

-- 테이블 그림 숨기기(true) / 띄우기(false)
create or replace function public.draw_admin_table_set(p_store text, p_table text, p_hidden boolean) returns void
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  insert into public.draw_tables (store, table_no, hidden) values (p_store, left(p_table, 10), p_hidden)
  on conflict (store, table_no) do update set hidden = excluded.hidden;
end $$;

create or replace function public.draw_admin_table_delete(p_store text, p_table text) returns void
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  delete from public.draw_tables where store = p_store and table_no = p_table;
end $$;

-- 스크린샷 요청 / 받기
create or replace function public.draw_admin_snap_request(p_store text, p_table text) returns void
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  insert into public.draw_tables (store, table_no, snap_req, snaps) values (p_store, left(p_table, 10), now(), '[]'::jsonb)
  on conflict (store, table_no) do update set snap_req = now(), snaps = '[]'::jsonb;
end $$;

create or replace function public.draw_admin_snap_get(p_store text, p_table text) returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  return (select jsonb_build_object('req', snap_req, 'at', snap_at, 'image', snap_image, 'list', coalesce(snaps, '[]'::jsonb))
          from public.draw_tables where store = p_store and table_no = p_table);
end $$;

create or replace function public.draw_admin_snap_clear(p_store text, p_table text) returns void
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  update public.draw_tables set snap_image = null, snap_at = null, snap_req = null, snaps = '[]'::jsonb
   where store = p_store and table_no = left(coalesce(p_table, ''), 10);
end $$;

create or replace function public.draw_admin_snap_del_one(p_store text, p_table text, p_idx int) returns void
language plpgsql volatile security definer set search_path = public as $$
begin
  perform public.draw_need_admin();
  update public.draw_tables set snaps = coalesce(snaps, '[]'::jsonb) - p_idx
   where store = p_store and table_no = left(coalesce(p_table, ''), 10);
end $$;

-- 실행 권한
revoke all on function public.draw_cfg(text), public.draw_need_admin() from public, anon, authenticated;
grant execute on function public.draw_info(text) to anon, authenticated;
grant execute on function public.draw_submit(text, text, text, text, text, boolean) to anon, authenticated;
grant execute on function public.draw_feed(text, bigint[], text) to anon, authenticated;
grant execute on function public.draw_snap_put(text, text, text, text) to anon, authenticated;
grant execute on function public.draw_is_admin() to authenticated;
grant execute on function public.draw_admin_get(text), public.draw_admin_set(text, jsonb),
  public.draw_admin_entries(text, timestamptz, timestamptz, text, boolean, int),
  public.draw_admin_float(bigint, boolean, int), public.draw_admin_delete(bigint),
  public.draw_admin_draw(text), public.draw_admin_unprize(bigint), public.draw_admin_purge(text),
  public.draw_admin_tables(text), public.draw_admin_table_set(text, text, boolean), public.draw_admin_table_delete(text, text),
  public.draw_admin_snap_request(text, text), public.draw_admin_snap_get(text, text), public.draw_admin_snap_clear(text, text), public.draw_admin_snap_del_one(text, text, int)
  to authenticated;
revoke execute on function public.draw_admin_get(text), public.draw_admin_set(text, jsonb),
  public.draw_admin_entries(text, timestamptz, timestamptz, text, boolean, int),
  public.draw_admin_float(bigint, boolean, int), public.draw_admin_delete(bigint),
  public.draw_admin_draw(text), public.draw_admin_unprize(bigint), public.draw_admin_purge(text),
  public.draw_admin_tables(text), public.draw_admin_table_set(text, text, boolean), public.draw_admin_table_delete(text, text),
  public.draw_admin_snap_request(text, text), public.draw_admin_snap_get(text, text), public.draw_admin_snap_clear(text, text), public.draw_admin_snap_del_one(text, text, int)
  from anon, public;

notify pgrst, 'reload schema';
