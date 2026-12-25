# PLAN – BrakeBol (hackathon PoC, deadline 26 Dec 2026)

BrakeBol 2.1.0 (`com.brakebol.app`) was built in the spec's phase order, works anywhere in India with live OpenStreetMap data, and runs on a standard commercial Android stack.

| Phase | Scope | Status |
|---|---|---|
| 1 | Engine + unit tests, GPS alerts (foreground location service, Hindi TTS), demo mode with a simulated ride | Built (real GPS first; demo secondary, SIMULATED everywhere) |
| 2 | Ride logging, after-ride vote, backend with batched idempotent sync, report card + CSV | Built (WorkManager sync, SQLAlchemy backend with SQLite/PostgreSQL) |
| 3 | Crossings (school/market hours, after dark, zone-aware hours from OSM), jolt detection, Open-Meteo weather with manual override | Built. Jolt and weather logic NOT field-tested |
| 4 | Manual report (stationary only), points, break reminder | Built |
| 5 | OSM/Overpass hazards anywhere + curve detection, tile cache with refresh when leaving the area, alert-distance setting, MVVM/Hilt/Navigation bottom-tab app (Ride, Map, Report, Profile), MapLibre map, onboarding, splash | Built, compiled, signed – **not device-tested** |
| 6 | Riding map + street names, Hindi voice queue, hands-free after-ride voice answers (SpeechRecognizer hi-IN), per-spot speed chart, report-card ladder (one alert change: earlier ×1.5 or new wording; after-change grading; baseline), demo speed + multi-rider SIMULATED runs, Room auto-migration | Built, compiled, signed (engine 84 run / 83 passed / 1 skipped; backend 49 passed / 1 skipped) – **not device-tested** |

## Architecture
```
engine/  pure Kotlin – EngineConfig (every threshold), WarningEngine, BreakReminder, VoteLabeler, JoltDetector, BrokenRoadRule,
         ReportCard, Points, osm/ (OverpassQuery+Parser, CurveDetector, OsmHazardBuilder, AreaTiles, HazardMerge, DemoRouteBuilder), demo/DemoRide
app/     MVVM. ui/ (navigation, onboarding, ride, riding, afterride, report, map, reportcard, profile, components, theme)
         ride/ (RideSessionManager, RideService [FGS type location], HindiSpeaker, JoltSensor)
         data/ (Room DB, DataStore settings, Retrofit APIs, repositories: Hazard, OsmArea, Weather, Sync, ReportCard; SyncWorker)
         di/ (Hilt AppModule)
backend/ FastAPI + SQLAlchemy; rules.py = Python port of the server-side rules
```

## Decisions
- **Real GPS ride is the main action**; the demo is a secondary outlined button, can be hidden in Profile, and every simulated pass/vote/jolt/report is flagged `simulated=true` and excluded from report cards and points by default.
- **Hazards from OSM at runtime**, cached per 0.02° tile in Room (14-day refresh). Overpass usage policy: identifying User-Agent, one request at a time, ≥30 s gap, 2-minute back-off after HTTP 429, mirror fallback. The ride refreshes tiles when the rider is within 1.2 km of an uncached area.
- **Play services Fused location** with automatic fallback to Android's GPS provider on phones without Play services.
- **Only "while in use" location**: the ride runs in a visible foreground service, so no background-location permission is requested (explained in onboarding).
- **Server optional**: empty URL = nothing leaves the phone except area queries to Overpass/Open-Meteo.
- **Alert distance multiplier** (Profile) clamps to ≥1.0 so the rider can only make warnings earlier.
- **Poor lighting message** ("आगे रोशनी कम है, धीरे चलें") is an addition – the spec lists no line for it.
- Server-side logic is duplicated in Python (rules.py); both sides are tested for the same rules.
- **Voice answers only after the ride, while stopped**, only if the rider turns them on; microphone asked for then, never during a ride; buttons stay as the fallback. Nothing is recorded or uploaded by BrakeBol (the phone's recogniser may use Google's online service).
- **One alert change per spot**, as the spec's ladder says; earlier timing can only make warnings earlier; new wording keeps the spec sentence.
- **Room auto-migration** for schema changes (every new non-null column has a default), so rides already stored on a phone are kept.

## Not built
- App-level unit/UI/screenshot tests (Paparazzi/Roborazzi skipped for time).
- Future scope per spec: camera detection, side-stand sensor, sleep detection, gear sensing, real reward partners.
