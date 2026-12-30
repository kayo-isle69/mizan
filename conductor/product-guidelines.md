# Mizan — Product Guidelines

- **Tone & Alerts:** Concise, factual, transparent. Every signal states its Shariah status, exact strategy conditions satisfied (`reason_summary`), reference levels (`Entry`, `SL`, `2R`, `ATR`, `Qty`), and data provider.
- **Manual Execution Boundary:** Mizan is strictly a signal & trade-journal system. It never executes orders automatically; all trades are placed manually on the user's trading platforms.
- **Visual Identity (Android — `DESIGN.md`):** Binance-inspired dark trading terminal (`#0B0E11` obsidian canvas, `#1E2329` surface card, `#2B3139` 1dp hairlines, `#EAECEF` primary text, `#FCD535` primary yellow CTAs & highlights, `#0ECB81` trading up / rule pass emerald, `#F6465D` trading down / rule fail coral, tabular monospace financial figures).
- **Security Discipline:** Public open-source repo (`kayo-isle69/mizan`). Never commit keys or local properties. Restrict Android `anon` access via Supabase RLS + safe `SECURITY DEFINER` RPCs.
