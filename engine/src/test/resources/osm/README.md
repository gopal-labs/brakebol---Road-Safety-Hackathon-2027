# OSM test fixtures

- `overpass_pune_recorded_2026-12-23.json` – a REAL Overpass API response recorded on 2026-12-23 for the bbox
  18.515,73.845,18.525,73.855 (central Pune) using the exact query `OverpassQuery.build` produces
  (served by the maps.mail.ru Overpass instance). Data © OpenStreetMap contributors, ODbL 1.0
  (https://www.openstreetmap.org/copyright). Used to check that parsing works on real data.
- `overpass_synthetic.json` – hand-made geometry (NOT OSM data) with known answers: a 90° bend, an 80° one-way
  bend, a gentle curve, a roundabout, a residential corner, speed breakers, crossings in school / market zones and
  unsupported tags. Regenerate with `python3 gen_synthetic_fixture.py`.
