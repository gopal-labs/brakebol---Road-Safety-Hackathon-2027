# BrakeBol · ब्रेकबोल

**Hindi voice warnings for two-wheeler riders before risky spots – anywhere in India – plus a report card that checks whether the warnings actually make riders slow down.**

Android app `com.brakebol.app`, version **2.1.0**. Hazards come live from OpenStreetMap for wherever you ride, sharp curves are computed from road geometry, and riders and phone sensors confirm or add spots.

> Proof of concept for the hackathon theme **"Protecting Two-Wheeler Riders and Pedestrians"**. The 2.1.0 APK has been compiled, R8-shrunk and signed but **has not yet been installed on a phone or used on a real ride** – see [TESTING.md](TESTING.md).

---

## 1. Theme and problem
Two-wheeler riders are among the most exposed road users in India, and pedestrians at busy crossings are hit by riders who arrive too fast. Riders usually know a road has "a bad curve somewhere" – but not *which* curve, *when* to brake, or that a school crossing is busy right now. Existing warnings (signboards, generic map prompts) are rarely checked: nobody knows whether they make anyone slow down.

Pedestrians need no app – they benefit when the riders approaching them slow down.

## 2. Solution overview
- **Real GPS rides first.** Tap *Start ride*; BrakeBol watches the road ahead in a foreground service and speaks a short **Hindi warning** before sharp curves, speed breakers, potholes / broken road, poor lighting and pedestrian crossings – only when the spot is *ahead in your direction* and you are *too fast for it*.
- **Works anywhere.** Hazards are downloaded live from **OpenStreetMap via the Overpass API** around the rider (speed breakers, crossings, hazard tags) and **sharp curves are detected from road geometry**. Areas are cached in ≈2 km tiles for offline rides and refreshed automatically when the rider leaves the cached area.
- **Earlier warnings in rain and fog** (live from **Open-Meteo**, or the rider's manual choice), **stronger crossing warnings** in school/market hours (zone-aware from OSM schools and markets) and after dark, and an optional "alert distance" setting that can only make warnings earlier.
- **After the ride** (never while moving) the rider answers "Was this spot risky? Yes / No" + a reason. Votes from 5+ riders label each spot. Manual reports are offered only when stationary.
- **Phone sensors** detect road jolts (accelerometer, gyroscope rejects tilts and drops, each phone against its own baseline) to find broken road.
- **Warning Report Card** per spot – passes, average approach speed, share at the safe speed, votes and a grade: *Not enough data / Warning works / Change the alert / Fix the road* – exportable as CSV.
- **Points** only for reports other riders or sensors confirm; daily cap; "Verified contributor" badge. No points for speed or distance.
- **Demo mode** (secondary, always labelled **SIMULATED**): a simulated ride over real OSM roads near you, or a bundled fallback route when there is no GPS or data.
- **Seamless Hindi voice assistant:** one voice queue so alerts never overlap (hazards pre-empt, stale lines are dropped), transient audio focus with ducking (music gets quieter, not paused), optional distance phrasing ("200 मीटर बाद, …"), a spoken end-of-ride summary, and **hands-free after-ride questions** – the rider can answer "Was this spot risky?" by voice (हाँ / नहीं + a reason, Hindi/Hinglish/English, Android speech recognition, hi-IN), only when stopped, with on-screen buttons always available. Microphone permission is asked only when the rider turns on voice answers; voice settings live in Profile.
- **Riding map** (MapLibre, OSM tiles) with the next hazard and the current **street name** matched from OSM roads, and a **per-spot approach-speed chart** after each ride.
- **Report-card ladder:** *Change the alert* offers one change (**warn earlier ×1.5** or **new wording**, the spec sentence kept), and passes after the change are graded separately (*Warning works* / *Fix the road*); **baseline** passes are logged before a spot's warning is published, and a warning is never withheld.
- **Simulator:** a demo-ride speed setting (1× / 3× / 5×) and a **multi-rider simulation** (N simulated riders × M passes through the real engine, labelled SIMULATED).
- **Privacy:** random device ID, no name/phone/account; full routes never leave the phone; nothing is uploaded unless the rider sets a server.

## 3. How it works
```
Fused GPS fix (1 Hz) ─► poor-fix filter ─► direction check (spot ahead? heading matches?) ─► speed check
   ─► distance check: d = max(100, v·2.5 + max(0, v² − vs²) / (2·2.0))  × rider multiplier (≥1)   [m, m/s]
      rain/fog: d × 1.4 and safe speed −20 %
   ─► one alert per spot per pass ─► beep + Hindi TTS (hi-IN) ─► pass log (speed ~200 m before, at the spot, alerted?)
Hazards: OSM (Overpass, cached per tile, refreshed when leaving the area) + server spots + own reports ─► de-duplicated
After ride ─► votes ─► WorkManager sync (only data near spots) ─► server labels, points, all-riders report card
```
| Rule | Value (all in `engine/src/main/kotlin/com/brakebol/engine/EngineConfig.kt`) |
|---|---|
| Warn when | speed > safe speed + 5 km/h, spot ahead (±50°), one-way spots only in their direction (±60°) |
| Gentle caution | crossings and known dangerous spots even below the trigger (≥10 km/h); unverified spots get a softer alert |
| Crossings | stronger in school hours (07–09, 13–15), market hours (17–21) – only the zone's hours when OSM shows a school/market nearby – and always after dark. Hours editable in Profile |
| Alert distance setting | ×1.0–2.0, can only make warnings earlier |
| Poor GPS | accuracy worse than 25 m or impossible jumps are ignored |
| Sharp curves (OSM) | bearing change ≥45° over 2×35 m arms on major roads; safe speed √(2 m/s²·R), clamped 15–35 km/h |
| Votes | <5 riders: Unverified · ≥60 % yes (recency-weighted, 30-day half-life): Risky · else Low risk. Votes never silence known dangerous spots |
| Jolts | vertical spike > max(4 × own std-dev, 3 m/s²); gyro > 2 rad/s = tilt; free fall = drop; ignored < 10 km/h |
| Broken road | jolts from ≥3 riders and ≥50 % of passes; removed only after ≥10 smooth passes from ≥3 riders |
| Report card | success = speed at spot ≤ safe speed; <5 alerted passes: Not enough data; ≥60 %: Warning works; else Change the alert; still below after a change: Fix the road. Baseline = passes before publishing (says so when none) |
| Points | confirmed reports only, once per spot, 30/day cap, trust drops after repeated wrong reports, badge at 5 confirmed + trust ≥80 % |
| Break reminder | "थोड़ा आराम कर लें" after 2 h of riding (a timer – not sleep detection) |

Hindi messages (verbatim from the spec): "आगे तीखा मोड़ है, अभी से धीरे ब्रेक लगाएं" · "आगे स्पीड ब्रेकर है, गति धीमी करें" · "आगे सड़क खराब है, धीरे चलें" · "आगे लोग सड़क पार करते हैं, धीरे चलें" · rain: "बारिश है, ध्यान से चलें" · fog: "कोहरा है, ध्यान से चलें" · break: "थोड़ा आराम कर लें". Added by us for poor lighting: "आगे रोशनी कम है, धीरे चलें".

**App architecture** – MVVM, single activity, Jetpack Compose + Material 3, Navigation Compose with a bottom bar (**Ride · Map · Report · Profile**), Hilt (KSP), Coroutines/Flow, Room, DataStore, Retrofit + kotlinx.serialization, WorkManager sync, Play services Fused location (falls back to Android GPS), MapLibre map with OSM tiles, Timber, R8 shrinking. Splash screen API, 3-page onboarding with permission rationale and a Hindi-voice check.

```
engine/   pure Kotlin (no Android): every rule, OSM/Overpass parsing, curve detection, merge, demo route builder + JUnit tests
app/      Android app  (ui/ screens + ViewModels, ride/ session manager + foreground service + TTS + jolts, data/ Room, DataStore, APIs, repositories, sync)
backend/  FastAPI + SQLAlchemy (SQLite by default, PostgreSQL via DATABASE_URL) + pytest; Dockerfile + docker-compose
data/demo fallback demo route + sample spots (SIMULATED rides only)
design/   gen_icon.py → adaptive vector launcher icon + icon_preview.png
```

## 4. Setup and run
**Install the app**: copy `BrakeBol-2.1.0-release.apk` to an Android 8.0+ phone and open it (allow "install unknown apps").

**First launch**: onboarding asks for precise location (used only during rides – the ride notification makes background access unnecessary) and notifications, and checks the Hindi voice (*Test alert voice*). If the phone lacks a Hindi voice: Settings → Text-to-speech → Google → Install voice data → Hindi (India); alerts still show on screen and beep without it.

**Real ride**: Ride tab → **START RIDE**. Mount the phone, volume up. The riding screen shows only speed and the next hazard; **Stop** and *Report a hazard here* appear only when you are stationary. After stopping, rate the spots you passed (or skip).

**Demo**: Ride tab → *Try a demo ride · SIMULATED* (can be hidden in Profile). Uses real OSM roads near you, or the bundled fallback route without GPS/data.

**Backend (optional)** – one command from the repo root:
```bash
./backend/run.sh                       # installs requirements, serves on 0.0.0.0:8000 (SQLite)
docker compose up                      # or: API + PostgreSQL
python3 -m pytest backend -q           # tests
```
Point the app at it: **Profile → Server URL** → `http://<laptop-LAN-IP>:8000` → *Save & test* → *Sync now*. Leave it empty to keep everything on the phone.

API: `GET /v1/hazards?min_lat&min_lon&max_lat&max_lon` · `POST /v1/upload` (batched passes/votes/jolts/reports + first-seen OSM hazards, idempotent by client UUIDs and batch ID) · `GET /v1/report-card[?hazard_id][&include_simulated]` · `GET /v1/points/{device_id}` · `GET /health`. Docs at `/docs`.

**Build from source**: JDK 17+, Android SDK 34 (build-tools 35). `./gradlew :engine:test :app:assembleRelease` (Gradle 8.9, AGP 8.5.2, Kotlin 2.0.21, KSP). Release signing reads `BRAKEBOL_KEYSTORE` / `BRAKEBOL_KEYSTORE_PASS`, else `../keys/wrc-release.jks` beside the repo; without a keystore the release APK is unsigned.

## 5. Data and components (with cost)
| Component | Use | Cost / licence |
|---|---|---|
| OpenStreetMap | map tiles, roads, speed breakers, crossings, hazard tags, schools/markets | free, © OpenStreetMap contributors, **ODbL 1.0** |
| Overpass API (overpass-api.de, mail.ru mirror) | live OSM queries around the rider; ≥30 s between requests, back-off on 429, identifying User-Agent | free public service, fair-use policy |
| Open-Meteo | rain, visibility, day/night (`/v1/forecast` current) | free for non-commercial use, data **CC BY 4.0** – credited in app |
| MapLibre Native Android 11.5.2 | map rendering | free, BSD 2-Clause |
| Android TextToSpeech | Hindi voice | free, on-device |
| Android SpeechRecognizer | after-ride voice answers (hi-IN); the phone's recognition service may send audio to Google if no offline Hindi pack is installed | free, part of Android |
| Jetpack Compose, Material 3, Navigation, Room, DataStore, WorkManager, Lifecycle, Core/SplashScreen, Hilt-Navigation/Work | UI & architecture | free, Apache 2.0 |
| Hilt / Dagger | dependency injection | free, Apache 2.0 |
| Kotlin, kotlinx.coroutines, kotlinx.serialization | language/runtime | free, Apache 2.0 |
| Retrofit, OkHttp (+ logging interceptor) | networking | free, Apache 2.0 |
| Google Play services Location | fused location | free, Android SDK licence |
| Timber | logging | free, Apache 2.0 |
| FastAPI, Pydantic, SQLAlchemy, Uvicorn, psycopg, SQLite, PostgreSQL, pytest, httpx, JUnit | backend & tests | free, MIT/BSD/Apache/PostgreSQL/public domain |
| Phone GPS, accelerometer, gyroscope | sensing | already in the rider's phone |
| Fallback demo data (`data/demo/`) | sample spots placed by the team along a real OSM route in Ajmer – **for SIMULATED rides only; not surveyed, no accuracy claim** | ₹0 |

Running cost of this PoC: ₹0 (public OSM/Open-Meteo services + laptop server). A hosted server would be a small VM; heavy use would need our own Overpass/tile server to respect fair-use policies.

## 6. Results (including failures)
Real results for 2.1.0 (25 Dec 2026), details in [TESTING.md](TESTING.md):
- Engine unit tests: **84 run, 83 passed, 0 failed, 1 skipped** (the skipped one is the opt-in live-Overpass test; with the recorded Jaipur Overpass response supplied via `BRAKEBOL_LIVE_JSON` it also passes: **84/84**). Covers distance formula, direction, speed trigger, rain/fog, alert-distance multiplier, crossings & zones, OSM parsing, curve detection, merge, demo route, votes, jolts, broken road, grades, points, break reminder, simulated demo ride, alert-change ladder, baseline, pass profiles, street-name matching, voice answer parsing, voice queue, multi-rider simulation.
- Backend tests: **49 passed, 1 skipped** (the PostgreSQL test runs only with `TEST_POSTGRES_URL`).
- **SIMULATED** (behaviour model, not rider data): in the engine's `SimulationTest` (simulated rider-behaviour model), 6 simulated riders over the bundled Ajmer demo route (36 rides, seed 11) graded all 10 spots – 3 *Warning works*, 7 *Change the alert*; after one alert change (warn earlier ×1.5), 3 of those 7 reached *Warning works* and 4 *Fix the road*. This shows the ladder runs end to end; it says nothing about real riders.
- Real OSM data through the Kotlin parser: a recorded Overpass response for a 2 km × 2 km box of central **Jaipur** (fetched 23 Dec 2026) parsed to 3 hazard nodes, 548 road ways, 51 schools/shops → **14 hazards**: 3 crossings (1 in a school zone), 11 sharp-curve hazards from 9 detected curves, 0 speed breakers (none are tagged in that box). A recorded **Pune** response gives 43 crossings (12 school-zone, 1 market-zone) and 3 curve hazards.
- Signed release APK 2.1.0 builds (R8 on, minSdk 26, targetSdk 34, APK Signature Scheme v2, verified with `apksigner`). During the build the app had one compile error (a type-inference error in the speech listener), fixed; no feature was dropped or stubbed.
- **Not yet done**: no real phone, no real ride, no night/rain/fog/rural-GPS test, no test across bikes and mounts. The riding map, street names, voice queue, voice answers, speed chart, alert-change buttons and the Room database migration have **never run on a device**. **We have no accuracy figures** and claim none. Curve detection depends on how carefully OSM mappers drew a road; tagging of speed breakers in Indian cities is sparse.

## 7. Demo and pitch links
- Demo video (2 min): **[DEMO VIDEO LINK – add after upload]** · script: `Demo_Script.pdf`
- Pitch deck (10 slides): `BrakeBol_Pitch_Deck.pptx` / `BrakeBol_Pitch_Deck.pdf` · **[DECK LINK – if uploaded]**
- Project summary: `Project_Summary.pdf` · submission answers: `Submission_Form_Answers.pdf`
- APK: `BrakeBol-2.1.0-release.apk` · source: `BrakeBol-source.zip`
- Repository: **[REPO LINK]**

## 8. Team
| Name | Role | Details |
|---|---|---|
| Gopal | Team lead | B.Tech CSE, Government Engineering College Ajmer |
| **[TEAM MEMBER 2]** | **[ROLE]** | **[BRANCH, COLLEGE]** |
| **[TEAM MEMBER 3]** | **[ROLE]** | **[BRANCH, COLLEGE]** |

Contact: **[EMAIL]**

### Credits
Map data © OpenStreetMap contributors, available under the Open Database License (ODbL) · Overpass API · Open-Meteo.com weather data (CC BY 4.0) · MapLibre Native · Android TextToSpeech · Android SpeechRecognizer · Jetpack Compose, Material 3, Navigation, Room, DataStore, WorkManager, Lifecycle, Core & SplashScreen (AndroidX) · Hilt/Dagger · Kotlin, kotlinx.coroutines, kotlinx.serialization · Retrofit, OkHttp · Google Play services Location · Timber · FastAPI, Pydantic, SQLAlchemy, Uvicorn, psycopg · SQLite, PostgreSQL · pytest, httpx, JUnit · Material Symbols icons (Apache 2.0).

### Future scope (not built)
Camera detection of people or animals, side-stand sensor, sleep detection, gear sensing, real reward partners.
