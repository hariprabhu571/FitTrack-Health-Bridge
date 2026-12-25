# FitTrack AI premium v4 implementation

Approved design concepts: [24 synthetic design screens](https://github.com/hariprabhu571/FitTrack-Health-Bridge/tree/project-handoff/docs/design/premium-v4). Concept figures are synthetic; the runtime uses saved or supported data only.

- Shared graphite/ice-blue neutral theme, high-contrast tabular metrics, readable icons, floating Home / Measure / Quick add / Timeline / Profile navigation, theme-aware dialogs and system-reduced-motion behavior.
- Quick add is a responsive overlay, preserving the underlying page; manual entry review remains available. Measure separates live and saved scale readings, manual entry and selectable-source Trends & History, with actual dates, points and deltas.
- Dashboard and Timeline display observed metrics, explicitly sourced events and aggregates. Water, workout and sleep expose saved records. Habit detail uses fixed semantic calendar colors and recorded status/targets. Nutrition uses daily and monthly coverage, unknown nutrients remain unknown, meal details display recorded provenance.
- Profile edits existing scale-estimate fields; settings/goals/reports/sync/reminders/insights use compact source-aware displays. Tape data preserves old preference keys and maintains snapshot history; body is an illustrative modest mannequin with actual mesh region hit testing, selected-region tape history and shape preview/edit. A scale does not measure regional fat and the app must never present fabricated regional percentages.
- Preserve package, signing identity, local records, actual BLE / Health Connect, demo isolation and existing import/export semantics.
- CI uses one verified signed APK, fresh release-unit tests, parallel independent dark/light screen groups and intact upgrade/history suite against signed build 47. Clean emulator snapshot cache is optional and never carries installed FitTrack data. Timing is measured rather than promised; do not reduce checks to hit a time target.

Verification status is recorded separately in the project-handoff assistant coordination log and actual CI artifacts; design mockups are not emulator results.
