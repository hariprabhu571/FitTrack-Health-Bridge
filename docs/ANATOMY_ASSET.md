# Optional muscle atlas

The bundled `app/src/main/resources/fittrack/muscle-atlas.ftz` is a static **adult male anatomical reference**, not the user's body, scan, measured fat distribution, muscle mass or personalization. It shows actual visible superficial muscle structures, bone and connective tissue. Deep structures remain naturally occluded. Normal Body Shape mode retains the existing CC0 MakeHuman geometry and illustrative tape-based deformation. Switching Current/Previous/Reference returns to Body Shape. Atlas mode still reads selected saved tape inputs through the same application data path, never converts them into individual muscle measurements.

## Attribution

human-muscle-rig © 2026 Robin Neubauer, licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/). Adapted from BodyParts3D, © The Database Center for Life Science licensed under CC Attribution 4.0 International (https://dbarchive.biosciencedbc.jp/en/bodyparts3d/).

FitTrack adapts the lite GLB by static rest-pose normalization, semantic cell-based coloration, macro tape region mapping, lossy 16-bit position/8-bit normal/color packing, and gzip compression. It retains the published triangular surface and its existing source regions. The source geometry includes the publisher's illustrative/generated elements identified in its metadata.

## Pinned source and reproducibility

- Release: https://github.com/robin38n/human-muscle-rig/releases/tag/v1.1.1 (commit c62373f)
- Official release size/hash listing: https://github.com/robin38n/human-muscle-rig/releases/expanded_assets/v1.1.1
- Archive: human-muscle-rig-male-1.1.1.zip, SHA-256 `2c211d55fe206a36a424148c1c5f18689922fe29b2f0ae731b1cab9257fe7421` (verified before processing)
- Internal source human-muscle-rig.lite.glb, SHA-256 `df1c57f7df00318df5d1f53a129ac6de22e3d77715e79c0e432bd7f9301ce5f9` (verified against archive SHA256SUMS)
- Source licensing and checksums: https://github.com/robin38n/human-muscle-rig/blob/main/docs/sources.md
- Runtime gzip asset SHA-256 `a7a3a350da3272079f495449f33186aa26380e74fe2c146d04ee8acfb090b2fb`.
- 39,324 triangles, 117,972 expanded triangle vertices, 233 source cells including 148 distinct visible muscle structures, 461,068 bytes compressed. All 12 native macro regions represented.

Rebuild with Python 3 and NumPy:
```sh
python scripts/prepare_muscle_atlas.py human-muscle-rig-male-1.1.1.zip app/src/main/resources/fittrack/muscle-atlas.ftz
```
The converter does not execute upstream code. All interpreted geometry structures and source license are verified, including cell consistency in every triangle.

Offline front/back CPU rendering was visually inspected; Android signed emulator tests remain the release gate for asset loading, interaction, GL rendering, mode transitions and performance.
