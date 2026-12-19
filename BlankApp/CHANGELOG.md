# A+ Study House — Changelog

All notable changes to this project are documented in this file.

## [Unreleased]

## [1.6.27] — 2026-12-19

### Fixed
- The update check no longer fails when a GitHub release has no notes (`"body": null`). This broke the check, the About → Updates screen and the startup update prompt on v1.6.26. The parser now accepts null `body` and `name` fields.

## [1.6.26] — 2026-12-19

### Fixed
- GitHub release APKs now include the Supabase URL and anon key. The release workflow writes `BlankApp/supabase.properties` from repository secrets `SUPABASE_URL` and `SUPABASE_ANON_KEY` before the build, so a published APK can log in again.
- A release build with empty Supabase settings now fails instead of producing a broken APK. The Gradle task `checkSupabaseConfig` guards `assembleRelease`, and the workflow also checks that the built APK contains the Supabase URL before it publishes.

### Added
- A visible **Update available** dialog on app start. It appears when the startup update check finds a newer version, shows the new version and size, and has **Update now** (downloads and opens the installer) and **Later** (hides that version until a newer one is released). The About → Updates screen still works as before.

## [1.6.25] — 2026-12-19

### Changed
- The app now works with no email at all for the moment. The **Forgot Password?** link on the login screen is hidden, and its screen cannot be reached. The **Change Password** / "Email yourself a reset link" option is hidden on the parent and owner profile screens.
- No password reset email is requested from Supabase while email is off. If the reset code is called anyway, it returns a plain message that the school office handles password resets and sends nothing.
- Login and signup work as before, because Confirm email is off in the live Supabase project, so signup sends no confirmation mail. No screen shows a "check your email" message or a technical mail error.

### Turning password reset emails back on later
- Set `PASSWORD_RESET_EMAIL_ENABLED = true` in `BlankApp/app/src/main/java/com/aplusstudyhouse/app/data/AuthRepository.kt` (change `false` to `true`). Make sure Supabase can send auth emails (SMTP is set up) before turning it on. The Forgot Password link/screen and Change Password screens return automatically because they check this same flag.

### Resetting a parent password by hand
- Margaret can reset a parent's password in the Supabase dashboard: go to **Authentication → Users**, find the parent by email and open their row, set a new password and save it, then tell the parent the new password. The app does not send any email for this. The same steps are in `BlankApp/README.md` and `BlankApp/supabase/SETUP_GUIDE.md`.

## [1.6.24] — 2026-12-19

### Changed
- The login and create-account screens no longer ask for payment or the R500 fee. Creating an account now goes straight into the registration forms.
- New order for a new parent: create account → fill in all child and parent details → submit the application → choose **Pay by card**, **Pay cash** or **Already paid**. The R500 amount is shown only on that final choice screen.
- Removed the old payment step from the registration form flow. The registration form now has 8 steps and ends at Submit.
- A waiting parent with no chosen path can use only their own registration form and application. All other app data stays blocked. App content stays blocked until they choose a path.
- The server refuses to save a signup path until an application has been submitted, refuses PayFast before the card path is chosen, and refuses owner approval before a path is chosen.
- After approval or PayFast confirmation, a parent with a submitted application enters the app without being asked to register again or pay the R500 again.

### Fixed
- The Waiting parents screen now shows only one title bar (the outer Settings title bar is hidden while the list is open).

### Removal note
- To remove one signup path later, hide its button in `SignupPathScreen.kt` (`showCardSignup` / `showCashSignup` / `showAlreadyPaidSignup`). The waiting list and rules live in migration `022_signup_path_after_registration.sql`.

## [1.6.23] — 2026-12-19

### Added
- Three signup paths for the R500 parent registration fee after the parent enters their details: **Pay by card**, **Pay cash**, and **Already paid**.
- Waiting account state with reason `cash` or `already_paid`. New accounts stay waiting until the school owner approves them or PayFast confirms the card payment. Parents cannot set their own account to active or change the reason.
- Owner-only **Waiting parents** list in Admin → Settings. Each row shows name, email, phone, child, date and reason, with **Approve** and **Remove**.
- A waiting parent sees only: "Your account is waiting for the school to confirm your payment." They cannot read or write app data while waiting.
- Approve or PayFast confirmation records the R500 registration payment once, so the parent is never asked for the R500 again (registration payment step and new registration invoice are skipped).
- The card checkout now refuses to start for cash / already-paid signup paths and for parents who already have a verified registration payment.

### Removal note
- The signup buttons, waiting list and database rules are separate from normal parent accounts. To remove one signup path later, hide its button in `CreateAccountScreen.kt` (the `submitSignup("...")` button block); existing approved accounts stay active and unchanged. The waiting list and rules live on the admin side and in migration `021_signup_waiting_accounts.sql`.

## [1.6.22] — 2026-12-18

### Security
- PayFast checkout amounts and invoice ownership are resolved server-side for single invoices, Pay-All batches and registration fees; client-supplied amounts are ignored.
- PayFast ITN verification now checks payments against invoice totals (or the configured registration fee) instead of client-created payment rows.
- Parents can no longer promote their own profile to admin, or create verified/tampered payment rows.

### Fixed
- Removed the stale certificate pin that blocked all app connections to Supabase after the certificate rotated.
- Registration-fee PayFast payments are now recorded when PayFast confirms them.

### Added
- Branded PDF invoice/receipt generation with Android share support.
- Monthly invoice billing periods and a database uniqueness index to prevent duplicate generation.

### Fixed
- Monthly first-child versus sibling pricing is calculated per family rather than by global student order.

## [1.6.21] — 2026-10-12

### Fixed
- Restored release APK signing after correcting the duplicate Android `defaultConfig` configuration.
- Added the next version code so the release guard accepts the signed rebuild.

## [1.6.20] — 2026-10-12

### Added
- PayFast support for the school's merchant account (`PAYFAST_MERCHANT_ID=23328942`): PayFast Pay-All batch checkout + ITN webhook verification

### Added (migrations)
- `014_batch_id_on_payments.sql`: `payments.batch_id TEXT` column for PayFast Pay-All batch checkout grouping (idempotent `ADD COLUMN IF NOT EXISTS`)
- `015_payfast_verify_token_setup.sql`: no-op documentation migration; the verify token is stored in `private.payfast_settings` (migration 018) rather than a Postgres parameter, because `ALTER DATABASE SET` is not permitted for the postgres role on shared Supabase (returns 42501)
- `016_invoice_reference.sql`: `invoices.reference TEXT` column so invoices carry a human-readable parent/student reference
- `017_project_fee_quarter_config.sql`: no-op documentation migration ensuring `project_fee_quarter` exists in `app_config` on fresh environments
- `018_payfast_verify_token_private_table.sql`: creates `private.payfast_settings` and rewrites both PayFast verify RPCs to read the shared verify token from there

### Added (verify RPCs)
- `011_lock_down_payfast_verification_rpcs.sql`: `verify_payfast_payment` and `verify_payfast_batch_payment` now require a shared `p_verify_token`; the legacy no-token 3-arg overload from migration 008 is dropped so no authenticated user can mark invoices paid without paying
- `REVOKE` signatures corrected to match the actual function arg orders; `set_payfast_verify_token(TEXT)` RPC granted to `service_role`

### Added (edge functions)
- `payfast-create-payment`: builds the PayFast checkout URL from the merchant config (Deno env `PAYFAST_MERCHANT_ID`, `PAYFAST_MERCHANT_KEY`, `PAYFAST_PASSPHRASE`, `PAYFAST_MODE`)
- `payfast-itn`: PayFast ITN webhook callback — verifies the PayFast signature (MD5), checks the verify token, then calls the matching verify RPC to mark payments verified (and invoices paid for batch payments)

### Added (secrets — live on the project)
- `PAYFAST_MERCHANT_ID`, `PAYFAST_MERCHANT_KEY`, `PAYFAST_PASSPHRASE`, `PAYFAST_MODE` (production), `PAYFAST_VERIFY_TOKEN` — set and confirmed; the verify token is also stored in `private.payfast_settings`

### Remaining manual step
- Set the PayFast dashboard ITN notify URL to `https://lhybcueknuarolxjuoqi.supabase.co/functions/v1/payfast-itn` (Settings → Integration) so completed payments actually mark invoices paid

## [1.6.19] — 2026-10-05

### Added
- Invoice config: school fees are now configurable via Supabase `app_config` (`registration_fee`, `monthly_fee_first_child`, `monthly_fee_sibling`, `project_fee_grade_6`) instead of hardcoded Kotlin literals — A+ Study House and pilot schools can set their own values without an app release
- New `FeeConfig` data class and `getFeeConfig()` entry point that fetches all fee values from `app_config` with safe fallbacks (R500 / R1700 / R1650 / R380) when the backend is unreachable

### Changed
- `generateMonthlyInvoices()` now reads monthly fees from `app_config` instead of the hardcoded R1700 / R1650 literals
- `createStudentFromApplication()` now reads registration and project fees from `app_config` instead of hardcoded R500 / R380 literals
- Registration submission payload now carries the configurable registration fee from `app_config`

### Added (migration)
- `013_fee_config.sql`: inserts the four fee keys into `app_config` with school-default values (idempotent `ON CONFLICT` upsert)

## [1.6.18] — 2026-10-05
