# FitTrack AI — Approved UI Specification v3.1

Status: DESIGN LOCKED for direction, IMPLEMENTATION IN PROGRESS. This document defines acceptance criteria, not proof of completed screens.

## Visual tokens
- Black `#000000` dark background, white `#FFFFFF` light background.
- Dark surface `#0F0F11`; light surface `#F7F7F9`. Text uses accessible contrast, not assumed to be pure white everywhere.
- Accent pale violet `#C0B2E1` dark / `#7E6AA7` light; use sparingly for selected controls and focus.
- Status pale green `#9BC6AC` dark / `#498360` light, pale red `#D99DA1` dark / `#A95862` light; status-only.
- No rainbow cards, neon glow, decorative gradients or saturated backgrounds.
- 8pt spacing grid, rounded 12–20dp cards, clear hierarchy, minimum 48dp touch targets, responsive layout.
- System/dark/light theme choices, dynamic text sizes and screen reader labels.

## Motion system
- Bottom navigation: subtle 160–240ms selected icon transition with tactile press scale and accessibility feedback.
- Page transition: 200–300ms crossfade/slide; respect Android animator duration scale and reduce motion.
- Cards: content transitions without blinking or zeroing saved measurements.
- Graphs: short animated interpolation, no misleading numeric interpolation.
- 3D model: 60fps target on capable devices, gestures for rotate/pinch, accessible alternative.

## Screen inventory
1. Home: latest synced steps, sleep, nutrition, weight, daily consistency score (not medical), today's manual and automatic habits, last-sync indicators.
2. Daily timeline: source-labeled chronological events, filter, deduplication.
3. Habits overview: create/edit/archive habits, automatic source rules, manual checkboxes, daily/weekly/monthly, empty/error/loading.
4. Habit detail: 30/90/custom-day calendar grid, completed/missed/no-data/future, customizable semantic colors, completion percentage, current/best streak, habit edit.
5. Weight & Body Composition: HB-411 live connection, separate live weight, latest saved card values with timestamps, BMI, fat, muscle, water, protein and supported estimates, stable save, previous/current comparison, history.
6. 3D Body: anatomical offline mesh, circumference-driven deformation (wrist/neck/chest/waist/hip/arm/thigh), rotate, zoom, tap regions, before/after, no claim of scanned body or regional-fat measurement.
7. Tape Measurements: editable centimeters, input validation, local persistence and ratios.
8. Nutrition: daily kcal/macros, meals, photo/manual entry, source labels, import/sync only when supported; SnapCalorie direct API not assumed.
9. Analytics: weight/BMI/fat/muscle/steps/nutrition/sleep/habit trends with 7/30/90/365 day filters.
10. Sleep: duration, source, consistency and trends.
11. Goals & Plan: automatic and manual goal evaluation, target progress.
12. Reports: weekly/monthly summaries and export.
13. Insights: offline rules first; optional AI, transparent evidence and uncertainty.
14. Reminders: configurable local notifications.
15. Data Sync Center: Health Connect, HB-411, nutrition sources, last sync, permissions, priority/dedup, failures.
16. Profile: goals, device state, progress.
17. Settings: appearance, units, habit colors, accessibility, privacy, backup/restore, data export.
18. Quick Add: food, water, workout, habit, weight and measurement entry.

## Non-negotiable data rules
- Saved cards never reset to zero when HB-411 reconnects; separate transient live panel from persistent latest-known values.
- Missing new values retain previous values only with their **original timestamp/source**.
- No invented metric readings, no fabricated successful sync, no duplicate saves.
- Keep existing HB-411 decoding, Health Connect permissions and on-device history.
- Show nutrition source integration as unverified until real supported import/API/Health Connect data is tested.

## Delivery phases
A. Shared palette + existing screen adoption (started).
B. Navigation shell and all screen layouts/empty states.
C. Measurement-responsive anatomical 3D mesh.
D. Real sync, data rules, analytics and persistence.
E. Automated tests, device QA, accessibility checks and latest matching APK.
