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
