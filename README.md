# My Budget — local-first Android budget tracker

A private, local-first household spending tracker built with Kotlin, Jetpack Compose and Room. No bank login, passwords, PINs, Firebase or cloud sync are used.

## Features
- Monthly dashboard with previous/next month navigation and CAD spending totals.
- CSV import and export using Android's document picker.
- CSV import supports common statement columns for date, description/merchant, debit, credit, amount, currency, account/source, category and transaction type.
- Duplicate detection for repeat imports.
- Find Duplicates review scans all unlinked transactions using amount, currency, direction, date proximity and merchant/description similarity; users can merge, delete an individual record after confirmation, or keep both. Merging preserves the removed rows' source and description details in the retained transaction.
- Built-in and custom categories.
- Automatic merchant categorization and saved merchant rules learned when a category is selected during manual transaction editing.
- Monthly budget per category, with progress and remaining/over-budget amounts.
- Manual transaction entry, editing and deletion.
- Purchase, income, refund, fee, transfer, card-payment, hold and review classifications.
- Room database migration preserves the existing transaction table while adding category and merchant-rule tables.
- Android home-screen widget for monthly net card spending and remaining $2,500 budget.
- Notification-listener starter for opted-in banking app notifications.

## v0.19.0: reversible duplicate merging and custom budget groups
- Strong, mutually unique cross-source matches are merged automatically. Each original source record and its receipt keys are retained in a reversible archive. Ambiguous matches remain visible in Activity; linked transfers and same-source purchases are not automatically collapsed.
- Activity → Duplicate center → Recently auto merged shows merge history. Transaction details list all archived copies. Separate restores the original source, transfers its receipt keys and saves the distinct-pair decision.
- Budget → Edit category groups supports custom groups and renaming built-ins without changing group IDs or past limits. Remove empty custom groups only after moving categories and clearing limits.
- Household group limits automatically sum monthly category allocations, including overrides and zero freezes. Explicit existing manual caps are preserved; choose automatic, independent cap, or no limit for each group/month/scope. Credit-card limits remain independent by default. Unallocated and overallocated amounts are shown without double counting.
- Non-destructive Room migration 14 → 15 and backup version 9 preserve merge archives, dismissed pairs and group definitions. Earlier merge notes are visible but do not contain enough data to reconstruct their original rows.

## v0.18.0: expanded analytics and reliable capture
- 15 additional custom widget metrics, nine additional visualizations, and a widget/chart gallery.
- Read the last five active selected-source notifications with actual completed counts. Historical transaction lists preserve individual amounts and explicitly dated rows; undated or historical rows remain in Review.
- Conservative account routing by source institution, explicit account type, currency and user rules; repair existing unconfirmed notification rows and choose/remember masked account suffixes in Quick Review.
- Separate new/merged/replayed/possible duplicate outcomes; capture history links to the retained transaction even after a merge.
- Full-height screenshot import preview, real portfolio account picker, editable OCR rows, geometry-aware parsing, and tiled recognition for long screenshots.
- Global compact display option, including smaller linked-transfer cards, ledger rows and account/dashboard cards.
- No database schema or development signing identity changes.

## v0.17.0: adaptive dashboards and transaction review
- Custom independent account/category/household widgets, compact and wide cards, chart styles, reordering, and saved screen presets.
- Quick review from transaction rows, long press, swipe, and a unified inbox; selection-based bulk editing and deletion. Existing duplicate, pending, and linked-transfer protections are retained.
- Account activity summaries, transaction calendar, global search, selectable appearance themes, and a privacy curtain.
- Existing database, package identity, imports, backup and signing workflows remain compatible.

## v0.12.1: reconciliation and compact card hotfix
- Reconcile balance can update the current account snapshot or save a comparison only. It preserves transaction history, linked transfers, and investment contribution baselines. The check and snapshot are committed atomically.
- Compact layouts support 16 numeric dashboard cards, including the default net-worth and card-spending cards. Numbers pair even when a chart separates them; full-width charts keep their relative order. Tap a compact card for full details. Narrow screens and large accessibility fonts retain a readable single-column fallback.

## v0.12.0: compact interface and permanent signing
- Fixed screen toolbar makes edit, month navigation, import, review and quick actions reachable without scrolling to the top. The dock highlights active destinations and flags review work. Switching screens opens its own list, not the previous screen's scroll offset.
- The layout editor has separate My cards and Add cards views; adjacent income, expense, savings and savings-rate cards can appear side by side, with a per-screen toggle and accessible single-column fallback for narrow screens or large fonts. The selection and density preferences are portable in backups.
- Budget group cards use compact spending, limit and remaining rows with expandable category management, preserving all prior budget calculations and controls.
- Permanent release signing follows TVPro's owner-controlled approach, with a separate key for this application. See [one-time signing setup](docs/SIGNING.md). Owner-signed releases require the pinned owner certificate. Private development builds can instead be signed locally with a separate retained signing identity pinned in the repository; unsigned CI signing inputs contain no private key.
- A legacy debug-signed installation may need one final reinstall after a verified encrypted backup, including separately protecting vault fields that cannot be exported. Future releases with the same signer and package can update normally.

## Custom screen layouts (v0.11.2)
- Every main tab and seven detail views have a screen-specific **Edit** layout action. Settings also provides a central **Customize another screen** menu.
- Add, remove, reorder, search and reset cards independently. Home's existing selection is retained on upgrade.
- Budget has all 39 dashboard metrics, seven individual budget group cards, and one optional card per expense category, in addition to full planning and category-management sections.
- Portfolio, Activity, Account Activity, Insights, Accounts, Bills & Subscriptions and Goals can include dashboard metrics. Account Activity labels those shared metrics as household-wide.
- Required transaction lists, search controls and backup access stay available even when optional cards are cleared. Layout changes affect presentation only, not balances or financial data.
- Portable backups include screen layouts; older backups without them restore the new screens to their defaults. Renamed categories may need to be reselected in the editor.

## CSV notes
The importer accepts common header names such as Date / Transaction Date, Description / Merchant, Debit / Withdrawal, Credit / Deposit, Amount, Currency, Account / Source, Category and Type. CSV files vary by bank and export option; verify imported totals and categories against the original statement. Unrecognized rows are skipped and reported. Re-importing the same source rows is deduplicated using a stable fingerprint.

## Important safety and accuracy limitations
1. Notification formats vary by bank, app version and language. The parser is intentionally conservative and needs testing with redacted samples from each institution.
2. Android notification access is sensitive. This prototype does not yet include encryption-at-rest, biometric app lock, or editable package/account mapping. Duplicate suggestions are review-only; no transaction is automatically deleted. Do not enable real bank notification capture until those safeguards and parsing tests are completed.
3. Transfers are sent to review rather than silently treated as spending. Petrol authorization holds remain pending/review until reconciled with the final settled charge. Automatic hold pairing and e-Transfer matching are not implemented yet.
4. The $2,500 widget limit is currently a general monthly spending cap across captured/imported posted expenses. A future setting should restrict it to selected credit-card accounts only.
5. Notification capture remains disabled by default until an explicit package allow-list is configured in app shared preferences (capture / allowed_packages). This fail-closed behavior prevents unrelated notifications from being collected.
6. CSV import is a generic header-based importer, not a bank-certified parser. Always compare it with your bank's statement before relying on the result.

## Build
- JDK 17
- Android SDK 35
- Gradle wrapper generated in GitHub Actions
- Package: ca.personalbudget.local

## Household budget starting assumptions
- Monthly credit-card budget: CAD $2,500
- Car insurance: $600/month
- Phone: $165/month
- Internet: $60/month
- Enercare: $30/month
- Fuel: $225/month (usual range $200–$250)
- Groceries: $800/month
- Other/discretionary: $620/month

These are starting assumptions from the household budget discussion, not verified bank balances or live account connections.

## Stability release 0.3
- Source receipts make repeat imports idempotent across CSV, notification, screenshot and manual entry. Strong cross-source matches retain one ledger entry; uncertain matches are isolated in Duplicate Review and never counted until resolved. Distinct identical rows in a statement use occurrence numbers. No algorithm can distinguish every genuinely identical purchase from an ambiguous external record.
- Internal transfers link opposite sides atomically, and linked entries are excluded from income/expense totals. Portfolio accounts use the last balance snapshot plus subsequent posted movements; historical transactions already included in a snapshot must not be added again. Tap an account to see its activity.
- Strict file-wide date format detection and exact decimal-to-minor-unit conversion. CIBC Costco World account-name prefixes are removed from merchant display and classification while original text remains available.
- CAD summary uses configured USD/INR conversion rates; unconvertible currency amounts are excluded rather than treated as CAD. Backups support source receipts and category aliases; restore is atomic and makes an app-private recovery copy.
- CI runs JVM regression tests before assembling the APK. Device-level database upgrade, notification formats and UI behavior still require on-device validation.

## Wealth planning release 0.5
- Independent month-specific household and credit-card plans, expected income, prior-month rollover, payday allowance and per-month category limits. The dashboard ring/widget now count only transactions assigned to credit-card accounts; household totals remain separate.
- User-confirmed bill schedules (weekly through annual), payment history hints, due dates and amount-change alerts. Confirm payment manually; a bill never creates a ledger record.
- Savings goals use manual contribution totals or a dedicated account's balance. Portfolio journal tracks snapshots, realized results, dividends/interest and maturity dates; all investment prices and events remain user-entered and separate from the ledger.
- Account balance checks are non-destructive. Exact category splits use original cents and conserve converted totals; stale allocations are flagged instead of applied. Refunds link explicitly to a purchase, with cumulative amount validation. Tags, notes and filter presets are searchable.
- FX transfers can be explicitly linked when two eligible separate-currency legs already exist; no automatic FX guesses. Both native amounts remain visible, and neither counts as income or expenses.
- Local category review and unusual-amount hints. Read-only integrity check. Backups v4 include the new records; older versions still restore. Optional daily-on-open device-key recovery copies are authenticated/encrypted and device-bound, not a replacement for portable password-encrypted exports. Room database itself remains app-private but not SQLCipher-encrypted.
- Migration 9→10 only creates new tables; existing ledger records remain intact. New JVM regression tests and Android instrumentation coverage added.

### Additional 0.5 workflows
- Save account-and-header-specific CSV mapping profiles; export monthly plan/actual reports; use deterministic local search phrases such as "Costco over 100 last month". Import user-supplied ticker/price/currency CSVs with a value-change preview instead of relying on an undocumented market-data API.
- PDF statement OCR is local and preview-only (up to 30 pages / 25 MB). Ambiguous multi-amount rows are not guessed; users must select accurate candidates. Screenshot and PDF batches are atomic. Use CSV for unsupported statement layouts.
- Archive zero-balance closed accounts without deleting transaction history. Manual edits have an audit trail and can be undone only while their exact after-signature still matches. Receipt links use Android document access and do not copy receipt contents into backups.
- Account Details Vault is a separate non-exported screen for optional banking details. It requires a secure device screen lock, uses authentication-bound Android Keystore AES-GCM encryption, blocks screenshots, clears decrypted fields on backgrounding or timeout, and keeps vault ciphertext outside ordinary database/backup payloads. Vault contents are device-bound and may become unrecoverable if the screen lock is reset or the app/device is replaced. Banking passwords/PINs are optional; a dedicated password manager is preferable.

### Investment funding and total-value tracking (v0.6)
In Portfolio, create an Investment account (e.g. Wealthsimple TFSA) and select **Track deposits + total value**. Enter the account's latest combined securities and cash value, its date, and confirmed historical gross deposits/withdrawals through a cutoff date. Use a date before the first deposit and zero amounts if importing the entire cash-funding history. The app counts confirmed transfer legs later than the cutoff, adjusts the last reported value for later cash funding, and shows a simple non-annualized gain/loss. Update the total value manually to reflect market changes. Keep separate accounts for different currencies or investment accounts.

Select the value-tracked account in the CSV wizard and map its activity type, date and cash amount. Explicit cash deposits/contributions and withdrawals become transfers; recognizable buys, sells, dividends, and fees are excluded. Ambiguous activity (including generic securities/account transfers) must be checked, not assumed to be cash. Confirm or link funding in Review. Cash running balances cannot replace the total investment value. Saved holdings remain editable but do not count a second time while aggregate mode is enabled. The existing backup and database upgrade preserve prior accounts and holdings.

### Compact portfolio and customizable Home (v0.7)
Portfolio now displays a responsive compact account grid grouped by account type, an allocation summary, and optional expanded holdings/history panels. Tap a tile for transactions or its action menu for editing, reconciliation, private details, investment funding, archive or delete. Investment tiles include separately counted holdings only once, and percentage shares use CAD totals only when all required exchange rates exist. Mini-lines show actual ledger changes after the saved balance, not fictitious historical prices.

Home > Edit Home lets you enable, disable and reorder 31 real-data cards. The selected layout persists on the device and is included in backups. Period-based cards follow the selected month; balance and funding cards show current recorded data. Budget and the optional Home spending-by-account card distinguish net expenses (posted purchases and fees minus refunds, excluding transfers and aggregate investment trades) from gross money-out (posted outgoing amounts including transfers). Tap a row to inspect the exact transactions.


### Budget groups
The Budget tab includes seven expense groups: Food & Dining, Shopping & Lifestyle, Bills & Subscriptions, Transportation, Unexpected & One-Time Expenses, Planned Irregular Expenses and Miscellaneous. Detailed transaction categories remain intact. Select All accounts or Credit cards to see scoped spending, configure month-specific group limits, and expand each group to see category totals. Manage category groups overrides automatic assignments without editing transaction records. A zero limit freezes spending; clear a limit to leave the group unbudgeted. Group and category limits describe the same spending and are never added together as expenses. Transaction details offer Essential, Discretionary, Unexpected and Recurring tags. Backup version 6 preserves assignments and group limits and supports older backups. Select Budget groups in Edit Home for a compact progress card.

### Integrated capture, cash flow and wealth planning (v0.11.0)

- Settings → Capture inbox shows the most recent 1,500 enabled-source notification or Gmail processing events, including ignored alerts, errors, replay/match counts and Review. Raw content is retained only for monetary candidates, is truncated/redacted, and the inbox is not exported in backups. Ledger receipts and captured transactions still survive backups.
- Settings → Capture automation rules routes enabled bank alerts or Gmail messages using an anchored masked account/card last-four match or a user-chosen text fragment. Conflicting rules, inconsistent currency and unknown transaction types stay in Review. Optional category, merchant and type overrides do not override uncertainty. CSV preview → Compare statement to account ledger identifies strong one-to-one matches, missing rows, possible matches and posted app-only rows within the CSV range. The as-of balance comparison is unavailable for a newer snapshot or aggregate investment account; it never overwrites history by itself.
- Gmail label import uses Google Identity Services and the direct Gmail read-only API. A user explicitly authorizes access, selects one custom label and pulls 50 messages at a time. No server, bank aggregator, stored token, attachments, automatic email modification or broad mailbox polling. Message identities are scoped to the Google mailbox and duplicate receipts survive deletion/backup. New Gmail rows remain Review until confirmed; routing rules or a fallback account help reconcile against CSV and notifications. To enable: create a Google Cloud project, enable Gmail API, configure OAuth consent (add the Google account as a test user if applicable), and register an Android OAuth client for package ca.personalbudget.local and the installed APK signing certificate SHA-1 (inspect Gradle signingReport or apksigner verify --print-certs). This repository does not provision an OAuth project; register the SHA-1 of your permanent signing identity after owner setup. Register the actual certificate used to install the app; a public release needs its own stable signing and consent setup. Authorization and real email parsing require on-device validation.
- Budget → Cash flow & safe to spend combines posted income/spending, user-defined payday/rental schedules, confirmed bill due dates, and monthly savings/sinking-fund reserves. Payday allocations are planning-only and cannot exceed their income schedule; explicit reserves replace, rather than double count, the savings allocations. The zero-based view uses the household spending limit and reserves once; the calendar shows scheduled-only liquidity. Missing exchange rates prevent a complete estimate. Optional Settings → Budget alerts gives a private OS notification when a configured limit is crossed; evaluated while the app/database or notification listener is running.
- Portfolio → Wealth planning links existing mortgage balances and Property assets, calculates estimated principal/interest payments using a user-selected compounding basis, shows projected payoff and equity, tracks manual TFSA/RRSP/FHSA room by owner and year (potential ledger funding is shown separately), calculates money-weighted return from verified dated opening/final valuations and funding, compares asset weights without double counting aggregate investment holdings, and models user-entered nominal/inflation-adjusted wealth projections and milestones. Maturity and dividend/interest history reuses the existing investment journal. The app does not calculate official tax room, quote current prices, or book mortgage principal/interest automatically. Verify lender, registered-account and investment statements.
- Database migration 12→13 adds new tables without changing the old ledger. Portable backup v7 includes advanced planning and routing configuration; v1–6 backups remain readable. Capture audit and OAuth sessions remain device-local. Update to the new version using the same signing key (or create/verify a password-encrypted backup before reinstalling).

- Home now offers 39 customizable cards, and Android launcher widgets offer 42 options, including the eight new cash-flow and wealth-planning measurements.

### v0.11.1 duplicate reconciliation
- Notification import receipts now retain the originating app. A uniquely matched bank and Google Wallet payment/refund can reconcile even if the Wallet account is not configured; amount/currency/direction, merchant and a short event time window must agree. Conflicting account assignments or weaker matches require review. Use Activity → Find duplicates to repair uniquely matched historical Wallet/bank pairs. Older source metadata is recovered where the original capture inbox or explicit notification header identifies it.
- Keep distinct stores exact transaction-pair decisions in the database and backup v8. Old saved group decisions are migrated where their transaction IDs still exist. Future scans respect these pairs; unrelated new records remain eligible for review. Migration 13→14 preserves the existing ledger.

### v0.20 — adaptive duplicate matching
- Mark any compatible pair manually from Activity selection, editor, quick review, transaction details, or Duplicate center. Choose the retained record; the archived original remains reversible.
- Match using ranked evidence, normalized merchants, source-specific time windows, account/currency/direction compatibility, and competition between similar purchases.
- Manual confirmations teach scoped merchant/source rules when the amount and timing agree. Review and forget rules in Duplicate center → Rules; separation disables a rule if it caused a mistaken merge. Learning is included in backups.
- Automatically rescan CSV/OCR batches and existing candidates; all successful merges appear in the archive. Do not auto-collapse conflicting accounts, linked transfers, holds, or indistinguishable same-source purchase occurrences.
