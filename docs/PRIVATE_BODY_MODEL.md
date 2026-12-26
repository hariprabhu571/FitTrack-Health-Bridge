# Optional offline body model
Body View > Select region > Import body model opens Android's local file picker.
The user supplies their licensed, prepared FTAB v1 gzip model. No protected
geometry is included in this repository, public builds, or backups. Valid files
are retained in app-private noBackupFilesDir; invalid replacements preserve the
prior model. The existing CC0 shape and optional anatomical atlas remain available
as fallbacks when the private model is absent or invalid.

The private model supports selected anatomical subgroup colors. The mesh is an
illustration, not a scan. Current/previous labels use saved tape measurements
only. The reference model preserves the original sculpt; adult profile height
scales template perimeters. Reference BMI 22 weight is an illustrative comparison
for adults 20+, not a prescribed weight or individual healthy target.

FTAB v1: gzip, big endian. Header 5 int32: magic 0x46544142, version 1,
vertex count, triangle count, templates=3 (reference/current/previous).
Each template: eight float32 baseline circumference cm at 178 cm
(neck/chest/waist/hip/upper_arm/wrist/thigh/calf) then per vertex interleaved
three int16 positions /30000 and three int8 normals /127. Common triangle list:
3 int32 indices, uint8 region ordinal, uint8 local subgroup ID.
New shoulder/back IDs append to original 0–11. See PrivateArtistBody.kt.
