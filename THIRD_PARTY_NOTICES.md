# Third-party notices

## LocalScale BLE broadcast decoder

The HB-411 advertising frame decoding implementation in `Hb411BroadcastDecoder.kt` is adapted from `BroadcastCodec.kt` in [LocalScale](https://github.com/anxkhn/localscale), copyright (c) 2026 Anas Khan, under the MIT License.

MIT License

Copyright (c) 2026 Anas Khan

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## Elink SDK

LocalScale bundles `AILinkSecretAndroid.jar`, `AILinkUtils.jar`, and native `libAILinkBle-lib.so` files. These SDK components may have licensing terms distinct from LocalScale's MIT-licensed application source. They have **not** been copied into this repository. Until the SDK's redistribution and use terms are confirmed and its binary integrated, the app cannot decrypt HB-411 measurements.

## UI fonts

The bundled Inter (Copyright 2020 The Inter Project Authors) and Playfair Display
(Copyright 2017 The Playfair Display Project Authors) fonts are unmodified fonts
distributed under the SIL Open Font License 1.1. Their complete license notices
are included with the font files in the app assets. Typeface assets ensure
the approved reference's editorial typography is consistent across devices.

The supplemental reference UI uses bundled subsets of DejaVu Sans (regular and
bold) and DejaVu Serif (regular), preserving their original Latin and selected
punctuation and symbol glyphs. DejaVu fonts are based on the Bitstream Vera fonts
and include public-domain DejaVu changes. Full copyright and redistribution
terms are included in `app/src/main/assets/fonts/LICENSE-DejaVu.txt`.

Dashboard metric values use a Latin/symbol subset of Lato Bold (SIL OFL 1.1; complete notice in `app/src/main/assets/fonts/OFL-Lato.txt`); the consistency numeral uses DejaVu Serif Bold under the existing DejaVu license.

## Open Exercises Dataset

Workout catalog and animated WebP illustrations by Laurent Wu, [Open Exercises Dataset](https://github.com/laurentwu/open-exercises-dataset), licensed [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Pinned commit: `02e4fd1a676455a4a7624d8d2d96cb8e2fd59e70`. FitTrack combines the English text and exercise metadata for local search and adapts eligible illustration backgrounds for light and dark themes. Original animation frames, dimensions, timing and loop are retained; uncertain illustrations are bundled unchanged to preserve equipment and anatomy. Every source asset is verified at the pinned commit before adaptation, and exactly one verified version per exercise is hosted in a versioned public GitHub release. Only the offline exercise catalog, attribution, original license, integrity index, and static first-frame thumbnails are bundled in the APK. Animations are downloaded when requested and cached locally; no personal workout or health data is part of those requests or releases. The attribution includes the original/adaptation counts and modification disclosure. Illustrations are not individual medical or coaching advice.
