# Mizan — Product Guidelines

- **Tone & Alerts:** Concise, factual, transparent. Every signal states its Shariah status, exact strategy conditions satisfied (`reason_summary`), reference levels (`Entry`, `SL`, `2R`, `ATR`, `Qty`), and data provider.
- **Manual Execution Boundary:** Mizan is strictly a signal & trade-journal system. It never executes orders automatically; all trades are placed manually on the user's trading platforms.
- **Visual Identity (Android):** Dark minimalist palette (`#111216` surface, `#1A1C23` card, `#2A2D34` hairline border, `#F5F1E8` Pearl White text, `#F59E0B` Amber Tier 1 glow, `#10B981` Emerald Tier 2 pulse, `#EF4444` Loss accent).
- **Security Discipline:** Public open-source repo (`kayo-isle69/mizan`). Never commit keys or local properties. Restrict Android `anon` access via Supabase RLS + safe `SECURITY DEFINER` RPCs.
