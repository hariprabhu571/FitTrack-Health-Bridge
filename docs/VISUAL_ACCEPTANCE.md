# Approved reference visual acceptance

The approved 24 reference pages are synthetic design concepts. They are not
screenshots of the installed product and their illustrative health values,
dates, writers or device connections are not facts. App behavior must still
use real supported values, and missing data must remain missing.

## Exact reference and evidence

- `scripts/approved_screen_manifest.json` pins the 24 local approved PNGs
  and the corresponding published WebP files from project-handoff commit
  `48916c8c817a3a963f8552e0753c55df7024b053` by SHA-256 and maps each to one
  named actual dark screenshot. Each required actual PNG has an app-owned XML
  hierarchy. The functional harness checks the actual signed APK checksum,
  package, version, foreground and behaviors separately.
- Both reference and actual images must be exactly 1080×2340. A different
  viewport fails instead of stretching, cropping, shifting, warping or
  aligning the app to the image. The complete app header, navigation, card
  edges, spacings, typography, icons, model and backdrop are compared.
- The approved boards are all dark. Light-theme, small-screen, permissions,
  entry forms, gesture and upgrade evidence remains in the existing functional
  matrix; do not invent a matching light reference.
- System exclusions are fixed top 80 px (status area) and final 44 px (system
  gesture area), not app chrome. The manifest starts with no application
  masks. If a genuine numeric/date/time difference requires exclusion, review
  the exact visible region in reference/actual, add a small common-coordinate
  rectangle with both strings and actual matching XML text node, and explain
  the reason in the review. This cannot move a value, hide its surrounding card,
  suppress absent features, or replace real recorded data with placeholders.
  App mask total cannot exceed 2%; all system-bars-only metrics remain visible
  when dynamic masks are used. Missing reference, screenshot or hierarchy is a failure.

## Owner-approved visual gate

Each screen must pass all four thresholds: mean absolute RGB difference ≤2.5
on the 0–255 scale; same-coordinate pixels with any channel delta >16 ≤5%;
unmatched gradient-edge pixels within a 2px contour tolerance ≤3%; worst
180×180 app tile changed fraction ≤12%. This detects both app-wide differences
and local layout/type/edge differences. The pixel metric has no spatial
tolerance; the separate contour metric is not OCR or proof of a font family.
These limits deliberately fail large visual divergences. On the supplied
24 pairs of original PNG versus published WebP only, measured maxima were
MAE 1.387, changed pixels 0.4416%, unmatched edge 2.0693%, worst tile 2.827%;
encoding noise alone passes. On 25 December 2026 the owner explicitly allowed up to 5% changed pixels to prioritize faithful design, color and overall sizing. This replaces the previous 1% changed-pixel threshold only; the other metrics, system masks, reference sources, actual evidence and functional tests are unchanged. An allowance is not a pass until all four thresholds are satisfied.

A failed page remains failed until the real signed APK is corrected and
captured again, or the owner explicitly approves a documented visual difference
without calling it a pixel match. Design-board and emulator evidence must never
be substituted for one another.

## Run locally

```bash
python -m pip install Pillow==11.3.0 numpy==2.2.6
python scripts/compare_approved_screens.py \
  --reference-dir /path/to/approved/24/PNG/files --reference-format png \
  --actual-dir /path/to/real/screenshot-artifacts --output visual-acceptance
```

The command exits 1 on any mismatch or missing screen. Inspect
`visual-report.json`, `visual-report.md`, the 24 comparison JPEGs,
pixel-difference maps and edge overlays. The JPEG contact strips are for human
inspection; all metrics use full-size decoded pixels. Original screenshot and
XML artifacts are retained separately. A second pass using
`--reference-format webp` reproduces the public CI baseline exactly. Avoid
duplicate screenshot names: use one successful evidence set for any
test-only exact-APK revalidation.

The independent CI visual-acceptance job consumes the current run's actual
dark screenshots and the pinned approved public assets. It does not rebuild,
omit tests, change signing, or substitute an APK. If a UI failure prevents a
screen from being captured, the visual report should expose the missing page.
For an isolated test-only correction, verify the byte-identical already-signed
APK and unchanged application build inputs before revalidating that shard,
and distinguish both original and revalidation job results in the record.
