# AlphaFlix v16 feature status

| Requested feature | v16 status | Notes |
|---|---|---|
| Profile chooser | Partial | Native chooser is available by long-pressing Settings; should be moved to a visible profile button. |
| Avatar | Partial | Emoji avatar picker. |
| Add/delete profiles | Implemented locally | Local device only. |
| Kids profile | Partial | Profile flag only; no catalog restriction enforcement. |
| Profile PIN | Implemented locally | PBKDF2-derived PIN hash. |
| App Lock | Implemented locally | PIN prompt when returning to the app. |
| Per-profile settings/data | Partial | WebView local storage is namespaced per profile; native/cloud preferences are not all separated. |
| Advanced search filters | Implemented client-side | Type/year/minimum rating/genre over returned search results. |
| Touch gestures | Implemented in web player | Horizontal seek and vertical brightness/volume gestures. Needs device testing. |
| Top 10 | Existing API integration retained | Ranking quality depends on `/api/top` data. |
| Trending | Not implemented | No verified endpoint/ranking contract supplied. |
| Recently Added | Not implemented as a verified section | No verified date-sorted API contract supplied. |
| Recommendations from history | Not implemented | Requires genre metadata and recommendation/ranking logic. |
| Real account login | Not implemented | Existing login is local; requires auth backend and secrets/config. |
| Cross-device sync | Not implemented | Requires authenticated cloud database. |
| Background new-episode alerts | Not implemented | Requires release feed + push service credentials/server. |
| Notifications channel/permission | Scaffolding added | Does not itself schedule or send episode alerts. |
| Automatic next episode | Partial | Existing web-player playlist path only. |
| Picture-in-Picture | Partial | Manifest capability flag only; lifecycle integration/test remains. |
