# AlphaFlix v17 — implementation status

## Added in this source package
- Supabase email/password sign-in client and encrypted local token storage.
- Supabase SQL schema for profiles, preferences, favorites, watch history, FCM devices and release events, with owner RLS.
- Cloudflare Worker: authenticated FCM device registration, admin notification endpoint, scheduled release-feed polling and deduplication.
- Firebase Messaging service and Android notification display hook.
- BuildConfig placeholders for public Supabase URL/anon key and Cloudflare Worker URL.
- Existing catalog/player `ApiClient` and stream URL flow intentionally left unchanged.

## Checks performed in this delivery
- Cloudflare Worker JavaScript syntax check (`node --check`): passed.
- All Android XML resources parse successfully: passed.
- Required SQL/Worker/Kotlin files exist: passed.
- Existing `ApiClient.kt` catalog endpoint and `streamUrl(realid)` implementation preserved byte-for-byte: passed.
- Full Android/Gradle compilation and emulator/device tests: not run in the source review; the checkout has no Gradle wrapper scripts/JAR and this environment has no installed Gradle or Android SDK.

## Not complete / not verified
- Supabase provisioning and remote migration application are not verified; repository files alone do not prove production setup.
- `app/google-services.json` is present for `com.alphaflix.app` (release). The debug ID is `com.alphaflix.app.debug`, so debug Firebase resources are intentionally skipped unless a separate real `app/src/debug/google-services.json` is supplied. Release package configuration is checked in CI; Firebase project health and actual FCM delivery are not verified.
- No Cloudflare Worker has been deployed; secrets and a compatible release feed are required.
- Cloud sync write/read for watch history and favorites is schema groundwork only; the current UI is not yet wired to sync these collections.
- Registration and sign-in require a Supabase email provider configured and a real project.
- Push delivery depends on Firebase service-account secrets and a valid release feed; scheduled polling interval is 10 minutes and cannot guarantee instant release detection.
- Kids filtering/enforcement, Trending/Recently Added ranking, recommendation engine, native PiP lifecycle and native auto-next are not implemented in this increment.
- Android build/device tests have not passed in this environment; do not label this a tested APK.

## Setup
1. Create/configure a Supabase project, enable Email auth, and apply migrations in order: `supabase/001_v17_schema.sql`, then `supabase/migrations/002_phase7_sync_hardening.sql`.
2. Provide the Supabase URL, anon key, and Worker URL in a private Gradle properties file; never use a service-role key in the app.
3. The checked-in Firebase client targets `com.alphaflix.app`. Register `com.alphaflix.app.debug` separately in Firebase Console and place its real JSON at `app/src/debug/google-services.json` only if debug FCM is needed.
4. Configure Worker secrets from `worker/.dev.vars.example`; set a JSON release feed with objects containing stable `id`, `title`/`name`, optional `body`, `published_at` and `deep_link`.
5. Deploy from `worker/` with Wrangler. Protect `/v1/admin/notify` using a long random `ADMIN_SECRET`.
6. Build locally with JDK 17, Android SDK 34 / Build Tools 34.0.0, and installed Gradle 8.2 (`gradle --no-daemon assembleDebug assembleRelease`). This checkout has no wrapper; CI pins JDK 17 and Gradle 8.2 and uploads both variants. CI release builds require a real config matching the release package. Release signing is optional; without all signing inputs, the artifact is explicitly unsigned.
7. Test sign-in, app restart/session persistence, token registration, push delivery and legacy stream playback on physical Android devices. A successful APK build does not establish that backend services are deployed or production-ready.

## Security notes
- Never put the Supabase service-role key, Firebase private key or Worker admin secret in the APK or repository.
- The legacy provider API credentials remain embedded in the pre-existing `ApiClient.kt` to preserve current API compatibility at this stage. Treat them as exposed: rotate them with the provider and move provider authentication behind a server-side proxy in a later migration. Do not reuse them as Supabase/Firebase credentials.


## Phase 4 — home discovery and Kids-mode filtering (implemented in source; device verification pending)
- Kids profiles are now exposed to the WebView through a native bridge flag.
- The native catalog bridge filters posts, Top results, details and episode lists for Kids profiles using explicit maturity labels (blocking 15+/16+/18+, R, TV-MA, NC-17) and common adult-only title/genre indicators.
- The Web UI applies a second filter to Continue Watching, catalog sections and recommendations, and shows a Kids-mode banner.
- Trending is labeled as profile-local and ranked from the available watch-history records; it is not presented as a global platform-wide trend.
- Recently Added is sorted only when the provider supplies a parseable added/published/created timestamp. If no reliable timestamp is available, the UI explains that it cannot truthfully sort by date.
- Recommendations score available catalog items against genres found in the active profile's local watch history. This is a lightweight on-device recommender, not a server-trained model.

### Phase 4 limitations
- The legacy provider data does not establish a complete, verified age-rating taxonomy. Unknown/unrated content is not guaranteed age-appropriate; keyword and metadata filtering is a best-effort guard, not a substitute for a curated kids catalog or parental supervision.
- Recommendations depend on genre metadata being present and on watch history existing in the active profile.
- Global Trending cannot be inferred from local viewing history. The existing `/api/top` section is retained separately and is not relabeled as a verified global trend.
- Recently Added depends on provider timestamps. Items without timestamps are intentionally not sorted as if their dates were known.
- Android/TV device tests and full Gradle compilation remain pending.


## Phase 5 — native Media3 player increment (source changes; device verification pending)
- Added a visible PiP action and PiP activity configuration for Android 8.0+ devices that support PiP.
- Added per-profile/per-content/per-episode local resume positions; progress is saved on pause/stop and cleared near completion.
- Added optional external subtitle intent fields (`subtitle_url`, `subtitle_mime`, `subtitle_lang`) and Media3 subtitle configuration. Media3 PlayerView track controls remain available for supported embedded/HLS tracks.
- Added optional next-episode intent fields (`next_realid`, `next_title`, `next_ep`) and automatic transition when a next item is supplied. The existing legacy `openPlayer(realid,title,ep,thumb)` entry point is unchanged.
- Added `AlphaBridge.openPlayerWithOptions(...)` for a caller that has the next episode and subtitle metadata.
- Existing `ApiClient.streamUrl(realid)` lookup and old player entry point remain unchanged.

### Phase 5 limitations / verification
- Auto Next only works when the caller supplies the next episode metadata through `openPlayerWithOptions`; the existing catalog flow does not yet provide that queue automatically.
- Subtitle support requires a valid subtitle URL and a supported MIME type; the existing catalog API flow does not currently discover subtitle URLs by itself.
- Resume is currently local to the device/profile. Cloud watch-history sync is not wired into PlayerActivity.
- PiP behavior, subtitle selection, resume correctness, HLS/MP4 transitions, and Android TV remote behavior require physical-device/emulator testing.
- XML parsing passed. Full Gradle/Kotlin compilation was not run because this environment has no Android SDK/Gradle wrapper JAR.
