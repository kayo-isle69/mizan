-- Mizan Halal Spot Trading Scanner & Overlay Schema
-- Isolated inside public.mizan_* tables on Supabase project eeSee.

-- 1. Persistent 5-candle retest state machine
create table if not exists public.mizan_active_setups (
  symbol text primary key,
  asset_type text not null check (asset_type in ('gold', 'crypto', 'stock')),
  breakout_level double precision not null,
  breakout_time timestamptz not null,
  retest_low double precision,
  retest_candle_time timestamptz,
  candles_since integer not null default 0,
  retested boolean not null default false,
  last_seen_time timestamptz not null,
  updated_at timestamptz not null default now()
);

-- 2. Permanent signal audit log + Realtime trigger + 100-trade manual journal
create table if not exists public.mizan_signals (
  id bigint generated always as identity primary key,
  created_at timestamptz not null default now(),
  tier integer not null check (tier in (1, 2)),
  symbol text not null,
  asset_type text not null check (asset_type in ('gold', 'crypto', 'stock')),
  shariah_status text not null,
  entry_price double precision not null,
  stop_loss double precision,
  tp_2r double precision,
  atr14 double precision not null,
  rsi14 double precision not null,
  ema7 double precision not null,
  ema14 double precision not null,
  ema28 double precision not null,
  volume_ratio double precision not null,
  reason_summary text not null,
  position_qty double precision,
  risk_usd double precision,
  provider_used text not null,
  acknowledged boolean not null default false,
  -- 100-trade manual execution journal
  trade_outcome text not null default 'PENDING'
    check (trade_outcome in ('PENDING', 'WIN', 'LOSS', 'BREAKEVEN', 'SKIPPED', 'EXPIRED')),
  actual_entry_price double precision,
  actual_exit_price double precision,
  pnl_usd double precision,
  pnl_r double precision,
  trade_notes text,
  logged_at timestamptz
);

create index if not exists idx_mizan_signals_created_at
  on public.mizan_signals (created_at desc);

create index if not exists idx_mizan_signals_symbol_created_at
  on public.mizan_signals (symbol, created_at desc);

-- 3. 7-day Sharlife API Shariah compliance cache
create table if not exists public.mizan_shariah_cache (
  cache_key text primary key,
  compliant boolean not null,
  status text not null,
  checked_at timestamptz not null default now()
);

-- 4. Android overlay pinned ticker config
create table if not exists public.mizan_overlay_config (
  id integer primary key check (id = 1),
  pinned_symbol text not null default 'XAUTUSDT',
  pinned_label text not null default 'GOLD',
  pinned_type text not null default 'gold' check (pinned_type in ('gold', 'crypto', 'stock')),
  updated_at timestamptz not null default now()
);

insert into public.mizan_overlay_config (id, pinned_symbol, pinned_label, pinned_type)
values (1, 'XAUTUSDT', 'GOLD', 'gold')
on conflict (id) do nothing;

-- 5. Private device-write authorization secret (zero anon access; validated inside SECURITY DEFINER RPCs)
create table if not exists public.mizan_private_config (
  id integer primary key check (id = 1),
  owner_token_hash text not null,
  updated_at timestamptz not null default now()
);

-- Row Level Security
alter table public.mizan_active_setups enable row level security;
alter table public.mizan_signals enable row level security;
alter table public.mizan_shariah_cache enable row level security;
alter table public.mizan_overlay_config enable row level security;
alter table public.mizan_private_config enable row level security;

drop policy if exists "mizan_signals_anon_select" on public.mizan_signals;
create policy "mizan_signals_anon_select"
  on public.mizan_signals for select
  to anon, authenticated
  using (true);

drop policy if exists "mizan_active_setups_anon_select" on public.mizan_active_setups;
create policy "mizan_active_setups_anon_select"
  on public.mizan_active_setups for select
  to anon, authenticated
  using (true);

drop policy if exists "mizan_overlay_config_anon_select" on public.mizan_overlay_config;
create policy "mizan_overlay_config_anon_select"
  on public.mizan_overlay_config for select
  to anon, authenticated
  using (id = 1);

-- Drop open anon UPDATE policy; writes must go through owner-token-verified RPCs.
drop policy if exists "mizan_overlay_config_anon_update" on public.mizan_overlay_config;

-- Helper: verify owner token against SHA-256 hash stored in mizan_private_config
create or replace function public._mizan_assert_owner(p_owner_token text)
returns void
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
  expected_hash text;
  provided_hash text;
begin
  select owner_token_hash into expected_hash
  from public.mizan_private_config
  where id = 1;

  if expected_hash is null then
    raise exception 'Mizan owner token is not configured';
  end if;

  provided_hash := encode(extensions.digest(coalesce(p_owner_token, ''), 'sha256'), 'hex');
  if provided_hash <> expected_hash then
    raise exception 'Unauthorized: invalid Mizan owner token' using errcode = '42501';
  end if;
end;
$$;

-- Safe owner-authenticated RPCs for the Android app
drop function if exists public.mizan_ack_signal(bigint);
create or replace function public.mizan_ack_signal(
  p_signal_id bigint,
  p_owner_token text
)
returns void
language plpgsql
security definer
set search_path = public
as $$
begin
  perform public._mizan_assert_owner(p_owner_token);
  update public.mizan_signals
  set acknowledged = true
  where id = p_signal_id;
end;
$$;

drop function if exists public.mizan_log_trade(bigint, text, double precision, double precision, double precision, double precision, text);
create or replace function public.mizan_log_trade(
  p_signal_id bigint,
  p_outcome text,
  p_owner_token text,
  p_actual_entry double precision default null,
  p_actual_exit double precision default null,
  p_pnl_usd double precision default null,
  p_pnl_r double precision default null,
  p_notes text default null
)
returns public.mizan_signals
language plpgsql
security definer
set search_path = public
as $$
declare
  updated_row public.mizan_signals;
begin
  perform public._mizan_assert_owner(p_owner_token);

  if p_outcome not in ('PENDING', 'WIN', 'LOSS', 'BREAKEVEN', 'SKIPPED', 'EXPIRED') then
    raise exception 'Invalid trade_outcome: %', p_outcome;
  end if;

  if (p_actual_entry is not null and (p_actual_entry <= 0 or p_actual_entry = 'NaN'::double precision or abs(p_actual_entry) = 'Infinity'::double precision))
     or (p_actual_exit is not null and (p_actual_exit <= 0 or p_actual_exit = 'NaN'::double precision or abs(p_actual_exit) = 'Infinity'::double precision)) then
    raise exception 'Entry and exit prices must be finite positive numbers';
  end if;

  update public.mizan_signals
  set
    acknowledged = true,
    trade_outcome = p_outcome,
    actual_entry_price = p_actual_entry,
    actual_exit_price = p_actual_exit,
    pnl_usd = p_pnl_usd,
    pnl_r = p_pnl_r,
    trade_notes = left(coalesce(p_notes, ''), 1000),
    logged_at = now()
  where id = p_signal_id
  returning * into updated_row;

  if not found then
    raise exception 'Signal % not found', p_signal_id;
  end if;

  return updated_row;
end;
$$;

create or replace function public.mizan_set_overlay_config(
  p_symbol text,
  p_label text,
  p_type text,
  p_owner_token text
)
returns void
language plpgsql
security definer
set search_path = public
as $$
begin
  perform public._mizan_assert_owner(p_owner_token);

  if p_type not in ('gold', 'crypto', 'stock') then
    raise exception 'Invalid asset type: %', p_type;
  end if;
  if p_symbol !~ '^[A-Za-z0-9._-]{1,16}$' or p_label !~ '^[A-Za-z0-9 ._-]{1,16}$' then
    raise exception 'Invalid symbol or label format';
  end if;

  update public.mizan_overlay_config
  set
    pinned_symbol = upper(p_symbol),
    pinned_label = upper(p_label),
    pinned_type = p_type,
    updated_at = now()
  where id = 1;
end;
$$;

revoke all on function public._mizan_assert_owner(text) from public;
revoke all on function public.mizan_ack_signal(bigint, text) from public;
revoke all on function public.mizan_log_trade(bigint, text, text, double precision, double precision, double precision, double precision, text) from public;
revoke all on function public.mizan_set_overlay_config(text, text, text, text) from public;

grant execute on function public.mizan_ack_signal(bigint, text) to anon, authenticated, service_role;
grant execute on function public.mizan_log_trade(bigint, text, text, double precision, double precision, double precision, double precision, text) to anon, authenticated, service_role;
grant execute on function public.mizan_set_overlay_config(text, text, text, text) to anon, authenticated, service_role;

-- Enable Supabase Realtime on public.mizan_signals (idempotent)
do $$
begin
  if not exists (
    select 1
    from pg_publication_tables
    where pubname = 'supabase_realtime'
      and schemaname = 'public'
      and tablename = 'mizan_signals'
  ) then
    alter publication supabase_realtime add table public.mizan_signals;
  end if;
end;
$$;
