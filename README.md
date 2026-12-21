# My Budget — Android local prototype (v0.1.0)

A starter Android Studio project for a local-first household expense tracker. No Firebase, cloud sync, bank login, passwords, or PINs are used.

## Included
- Kotlin + Jetpack Compose dashboard
- Room local database
- NotificationListenerService starter for opted-in banking app notifications
- Conservative transaction classifier (holds, transfers, card payments, refunds, purchases, review queue)
- Android home-screen widget showing posted purchase total and remaining $2,500 monthly card budget
- Initial account register: Scotia Momentum Visa, CIBC Credit Card, TD Bank, Scotia Chequing, Wealthsimple

## Important limitations of this prototype
1. It is source code, not an installed APK. Open in Android Studio, sync Gradle, build and install on an Android device.
2. Notification formats vary by bank, app version, and language. The parser is intentionally conservative and must be tested with redacted sample notifications from each bank.
3. Android notification access is sensitive. The app only stores notification text locally, but this starter does not yet include encryption-at-rest, biometric app lock, CSV import, editable account/package mapping, or a polished review/merge screen. Do not use it with real financial notifications until those safeguards and parsing tests are added.
4. The sample classifier flags transfers and petrol merchants for review. It does not yet automatically pair a petrol authorization with its settled charge or match both sides of an e-Transfer. Those need an explicit reconciliation UI and robust matching rules before automatic exclusion.
5. The widget queries posted PURCHASE records across all sources. Before production use, add a setting to restrict the $2,500 limit to selected credit cards and prevent debit purchases or investment transfers from being mixed into that cap.
6. Notification capture is disabled by default until an explicit package allow-list is configured in the app shared preferences (`capture` / `allowed_packages`). The package/account mapping UI is a follow-on task. This fail-closed behavior prevents unrelated notifications from being collected.

## Build
- Android Studio Ladybug or newer
- JDK 17
- Android SDK 35
- Gradle sync, then Build > Make Project

Package: `ca.personalbudget.local`

## Recommended next development milestones
1. Add notification source allow-list and per-package account mapping UI.
2. Add CSV import for Scotia, CIBC, TD and Wealthsimple exports.
3. Add a review screen to match pending fuel holds to final pump charges and pair internal transfers.
4. Add encrypted local storage (SQLCipher or encrypted database key management) and app lock.
5. Add account-specific budgets, payday allocation, and a widget refresh mechanism.
6. Add automated tests using redacted example notifications and statement exports.

## Household budget defaults to configure
- Monthly credit-card budget: CAD $2,500
- Car insurance: $600/month
- Phone: $165/month
- Internet: $60/month
- Enercare: $30/month
- Fuel: $225/month (usual range $200–$250)
- Groceries: $800/month
- Other/discretionary: $620/month
- Payday allocation draft (based on $2,400 net pay): card reserve $1,155; TD bills $450; emergency savings $400; home/travel $150; Scotia buffer $245.

These are starting assumptions from the household budget discussion, not verified bank balances or live account connections.
