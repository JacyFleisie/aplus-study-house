# A+ Study House

A school management app for parents and administrators. Built with Kotlin, Jetpack Compose, and Supabase.

## Features

- **Parent Portal**: Register children, view profiles, manage finances, message admin
- **Admin Dashboard**: Review applications, verify payments, manage students
- **Real-time Messaging**: Instant chat between parents and admin
- **Finance Management**: Invoice tracking, payment verification, cash recording
- **Registration Flow**: 9-step application with draft persistence

## Setup

### Prerequisites
- Android Studio (JDK 17+)
- Supabase account
- Android device or emulator

### Configuration

1. **Supabase Setup**
   - Create a new Supabase project
   - Run migrations from `supabase/migrations/` in SQL Editor
   - Create storage bucket: `proof-of-payment`
   - Create `app_config` table (see below)

2. **App Config Table**
   ```sql
   CREATE TABLE app_config (
     key TEXT PRIMARY KEY,
     value TEXT NOT NULL,
     updated_at TIMESTAMPTZ DEFAULT now()
   );
   
   INSERT INTO app_config (key, value) VALUES
     ('bank_name', 'Your Bank'),
     ('bank_account_name', 'Your Account Name'),
     ('bank_account_number', 'Your Account Number'),
     ('bank_branch_code', 'Your Branch Code'),
     ('registration_fee', '450'),
     ('transport_fee', '600'),
     ('aftercare_fee', '350'),
     ('stationery_fee', '200');
   ```

3. **Local Properties**
   - Copy `supabase.properties.example` to `supabase.properties`
   - Add your Supabase URL and anon key

4. **Build**
   ```bash
   ./gradlew assembleRelease
   ```

## Parent password resets (no email for now)

The app sends no emails at the moment. The **Forgot Password?** link and the **Change Password** reset-link screens are hidden. To turn password reset emails back on later, set `PASSWORD_RESET_EMAIL_ENABLED = true` in `app/src/main/java/com/aplusstudyhouse/app/data/AuthRepository.kt` and make sure SMTP is set up in Supabase.

If a parent forgets their password, Margaret resets it by hand in the Supabase dashboard:

1. Open the Supabase dashboard for the school project and go to **Authentication → Users**.
2. Find the parent by their email address and click their row.
3. Set a new password for the parent and save it.
4. Tell the parent the new password. Ask them to keep it private.

The parent can then log in with the new password. The app sends no email for this.

## Architecture

- **Frontend**: Kotlin + Jetpack Compose + Material 3
- **Backend**: Supabase (PostgreSQL + Auth + Storage + Realtime)
- **DI**: Hilt
- **Navigation**: Navigation Compose
- **HTTP**: OkHttp

## Testing

```bash
./gradlew testDebugUnitTest
```

## Deployment

- GitHub Releases: Signed APK published per version tag (v1.6.7+)
- Self-updater: App checks for updates via GitHub API
- Supabase: Edge functions (`payfast-create-payment`, `payfast-itn`) deployed via Supabase CLI; migrations applied to the live project

## Database Tables

| Table | Purpose |
|-------|---------|
| profiles | User accounts (parent/admin) |
| students | Student profiles |
| applications | Registration applications |
| invoices | Fee invoices |
| payments | Payment records |
| messages | Chat messages |
| medical_info | Student medical information |
| collection_persons | Authorized collection persons |
| student_sports | Student sports activities |
| documents | Uploaded documents |
| permissions | Permission requests |
| notifications | User notifications |
| app_config | App configuration (bank details, fees) |

## Backup Strategy

1. **Supabase Backups**: Enable daily backups in Supabase Dashboard → Settings → Database → Backups
2. **Manual Export**: Run `pg_dump` periodically to export the database
3. **GitHub**: All code and migrations are version-controlled in GitHub
4. **Recovery**: If project pauses, resume in Supabase Dashboard → Settings → Database → Pause/Resume

## Fee Structure

| Fee Type | Amount | Frequency | Auto-Generated |
|----------|--------|-----------|----------------|
| Registration | R450 (default; configurable) | One-time | ✅ On approval |
| Transport | R600 (default; configurable) | Monthly | ✅ On approval (if required) |
| Aftercare | R350 (default; configurable) | Monthly | ❌ Manual |
| Stationery | R200 (default; configurable) | Per term | ❌ Manual |

## License

MIT
