# FitTrack private cloud sync (opt-in foundation)

This is separate from Build 84. It does not change the existing local preference layouts
or move data into another database. Existing local FitTrack histories remain usable offline
and the existing demo/real storage isolation is preserved.

## Setup

Use a Supabase free project, with a region selected deliberately. Example migration:
`supabase/migrations/20261226152542_fittrack_secure_sync_foundation.sql`. It creates account-owned documents, tombstones,
and operation receipts with monotonic per-account revision allocation. It includes no real
health data, subscriptions, secrets or service-role key. The public RPC is a security-invoker
wrapper; the implementation is in a private schema with restricted grants and explicit
authenticated-user checks. Anonymous-auth users are denied.

Configure the mobile app with the project HTTPS URL and an **sb_publishable_** key only.
The app account is distinct from the Supabase dashboard account. Never embed an API
secret, service-role key, database password, dashboard login, or user password in the repo
or APK. Store access/refresh tokens and the sync journal in the Android Keystore-encrypted
sidecar. A publishable key alone does not grant access to any personal record.

## User consent and migration

- Cloud sync is off by default. Existing local records remain unchanged. Demo mode cannot
  connect or sync. Display the local record count before explicit opt-in.
- Creating a new app account does not enable sync; email confirmation may be required.
- The initial account binding is immutable to that project/account until an explicit
  future reviewed transfer process. Pause/disconnect cancels the scheduled job and clears
  the local encrypted auth session; no local or cloud health record is deleted.
- On opt-in, the first sync pulls remote records and accepts only safe inserts or updates
  where the current local copy still equals its previously observed base. Divergent records
  and remote deletions stop for conflict review; no destructive overwrite or automatic
  reset occurs. Existing legacy preferences/unknown unrelated fields are not wiped.
- The adapter explicitly selects completed exercise sessions (with their summary in one
  record), routines, local logs, habit definitions/check-ins/amounts, recognized scale
  readings, tape history, numeric profile, goals and portable date/time/weight display settings. Scale history is projected to recognized typed measurements and normalized numeric formatting; unknown imported text stays local. It excludes active workout drafts,
  raw preference dumps, credentials, private artist packs, photos (separate optional backup), preview data, device/theme state, reminders/OS notification permissions, and
  Health Connect cached records pending separate applicable consent/policy review.
- Local deletes generate cloud tombstones only after the record has an acknowledged
  remote base. Remote deletions and divergent records require a UI conflict-resolution
  review; this foundation deliberately does not implement an automatic delete/reset.
- Sync uses per-record compare-and-swap and idempotent operation UUIDs. One bounded batch
  is journaled before network writes; a lost response is retried with the identical
  operations. Unknown conflicts are blocking, not silently resolved.
- Automatic sync uses Android JobScheduler, network constrained, approximately hourly
  when permitted by Android; manual sync is also possible. It is not a guaranteed alarm
  or exact delivery interval. When disabled or offline, existing data remains accessible.

## Validation

`scripts/test_cloud_sync.mjs` uses an isolated PGlite PostgreSQL instance with synthetic
users, not a real project. Run in a throwaway directory with the migration copied as
`20261226152542_fittrack_secure_sync_foundation.sql`, then install `@electric-sql/pglite@0.3.14` and run
`node test_cloud_sync.mjs ./20261226152542_fittrack_secure_sync_foundation.sql`. It tests anon and anonymous-auth denial, per-user read
isolation, direct DML denial, receipt/counter restriction, operation replay/reuse, stale
batch atomicity, tombstones, revision cursor and account cascade.

`FitTrackCloudSyncTest` tests first migration, restore, persistent retries after lost
response, conflict safety, tombstones and consent/account binding with synthetic data.
Full Android emulator testing, real app account confirmation/sign-in, authorization
settings and consent UI, background scheduling and end-to-end phone recovery remain
required before production use. The code is never a substitute for an independent
review of consent, applicable health-data policy, data retention or regulatory obligations.

Maintain Free plan only; the user must explicitly authorize any future billing upgrade.
A paused project, exhausted quota or transient failure must never block the local app.
No personal records, access tokens or health data should be published to GitHub Releases.


## Health Connect cache remains device-local

FitTrackSync currently retains prior cached days, but successful Health Connect refresh
clears/replaces each domain over a rolling 30-day window; missing permission or failed
refresh retains previously visible values. Replaying cloud data into that cache would
risk reviving removed measurements or overwriting the current device's deduplicated
source selection. Consequently no `sync_days` documents are generated or restored by
this implementation. The reserved collection name is not an authorization to upload it.

A future derived-summary archive must be separate from live Health Connect data, preserve
dates, metric values and provenance, distinguish missing values from observed zero,
respect current permissions and withdrawals, disclose the intended cloud backup/restore
and provider, obtain explicit separate informed consent, and provide cloud deletion and
account controls. Raw sensors, session/meal IDs, origin package lists, source-exclusive
raw nutrition rows, and health-record metadata are not needed for a minimal daily summary.
Do not send them to cloud or write imported data back into Health Connect.

Official guidance: [Android health permissions](https://support.google.com/googleplay/android-developer/answer/12991134),
[Health Connect sync](https://developer.android.com/health-and-fitness/health-connect/sync-data),
and [Health Connect aggregate data](https://developer.android.com/health-and-fitness/health-connect/aggregate-data).
A separate production/privacy review is required before enabling any derived archive.

Reminders, including the reminder time embedded in habit definitions, stay device-local until a restore flow can safely explain and reschedule alarms
using the receiving device's timezone and notification permission. Habit cloud projection deliberately excludes reminder time; updates retain the receiving device's existing local reminder. A restored reminder
must not silently claim to be active on a different phone.
