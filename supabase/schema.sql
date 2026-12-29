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
  pinned_type text not null default 'gold',
  updated_at timestamptz not null default now()
);

insert into public.mizan_overlay_config (id, pinned_symbol, pinned_label, pinned_type)
values (1, 'XAUTUSDT', 'GOLD', 'gold')
on conflict (id) do nothing;

-- Row Level Security
alter table public.mizan_active_setups enable row level security;
alter table public.mizan_signals enable row level security;
alter table public.mizan_shariah_cache enable row level security;
alter table public.mizan_overlay_config enable row level security;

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

drop policy if exists "mizan_overlay_config_anon_update" on public.mizan_overlay_config;
create policy "mizan_overlay_config_anon_update"
  on public.mizan_overlay_config for update
  to anon, authenticated
  using (id = 1)
  with check (id = 1);

-- Safe RPCs for Android app (no direct anon INSERT/DELETE/column tampering)
create or replace function public.mizan_ack_signal(p_signal_id bigint)
returns void
language plpgsql
security definer
set search_path = public
as $$
begin
  update public.mizan_signals
  set acknowledged = true
  where id = p_signal_id;
end;
$$;

create or replace function public.mizan_log_trade(
  p_signal_id bigint,
  p_outcome text,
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
  if p_outcome not in ('PENDING', 'WIN', 'LOSS', 'BREAKEVEN', 'SKIPPED', 'EXPIRED') then
    raise exception 'Invalid trade_outcome: %', p_outcome;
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

  return updated_row;
end;
$$;

revoke all on function public.mizan_ack_signal(bigint) from public;
revoke all on function public.mizan_log_trade(bigint, text, double precision, double precision, double precision, double precision, text) from public;
grant execute on function public.mizan_ack_signal(bigint) to anon, authenticated, service_role;
grant execute on function public.mizan_log_trade(bigint, text, double precision, double precision, double precision, double precision, text) to anon, authenticated, service_role;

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
