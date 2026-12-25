# FitTrack AI — approved S24 Ultra reference layout implementation

Status: Build 54 functionally verified; strict visual gate is not accepted (0/24). This is a measured implementation specification, not a new visual design or an assertion of pixel parity.

## Source and coordinate system

- The original approved 24 boards are the source of truth. Their 1080 × 2340 pixel canvas is a normalized S24 Ultra aspect-ratio reference, not a physical Samsung screenshot.
- `reference-layout-spec.json` records measured element positions in original-reference pixels, as `[left, top, right, bottom)`. Hand-measured bounds are approximate and must be rechecked against the original pixels before claiming exact placement.
- Derive responsive content positions from the actual available app width / 1080; account for real system status/navigation/IME insets separately. Do not resize system chrome, overlap the cutout, crop content, or add invisible placeholders to force a screenshot match.
- Keep every layout native: editable labels, real input controls, tappable elements, charts driven by actual recorded values. Use intrinsic/expandable heights for large fonts, TalkBack and narrow screens. Preserve proper tap targets; a reference-visible pill may be smaller than its safe accessible hit region.
- Use reference-specific card geometry (not one generic wrap-content padding for all pages). Match outer bounds first, then inner text/plot/icon positions, actual typography, palette, stroke, corner radius, and curves. Match the reference’s decorative surfaces with native vector drawing or discrete decorative assets only; never flatten a whole app screen into one image.

## Data fidelity

The boards contain illustrative sample values, timestamps, charts and records. The production and demo app must keep their real stored/seeded values and consistent record counts. Do not hard-code sample numbers, invent a missing meal/photo, fabricate body composition or regional fat, or change source/permission states to obtain a visual score. Where a reference conflicts with a user-approved later instruction (e.g. modest trunks rather than shirt/pants), the later instruction supersedes that visual detail; record the exception instead of hiding it.

An editable form retains required data fields and real navigation even where an illustrative board omitted them. If static reference elements or alternate-screen backdrops conflict, document them for resolution instead of introducing false app state.

## Verification

1. Keep signed release compilation, all unit tests, 17 functional emulator groups, signed upgrade/history and 24 independent reference PNG/XML capture routes.
2. Use the same candidate APK identity and preserved capture metadata.
3. Use the existing raw strict 24-screen comparison unchanged. No broad masks, retiming, cropping, warping, substitute screenshots or relaxed thresholds.
4. Separately report measured static component geometry and distinguish true dynamic content differences; this supplementary diagnosis is not a substitute for the existing strict gate.
5. Only claim exact visual acceptance if actual evidence supports it. Functional success alone does not authorize the APK to be labeled an exact-match final release.

## Current baseline

Build 54 main `498a500246aaabed854fc7b4884ee54598b066a3`, [CI run 51772597738](https://github.com/hariprabhu571/FitTrack-Health-Bridge/actions/runs/51772597738). 53/53 unit and 17/17 functional groups passed, all 24 actual reference captures present, signed upgrade and history pass. [Official visual evidence](https://github.com/hariprabhu571/FitTrack-Health-Bridge/actions/runs/51772597738/artifacts/17843858471): 0/24 strict passes, mean changed-pixel fraction 23.66% (Build53 27.23%). No final APK was delivered.

This document is a development reference; use `ASSISTANT_COORDINATION.md` for current implementation and handoff status.
