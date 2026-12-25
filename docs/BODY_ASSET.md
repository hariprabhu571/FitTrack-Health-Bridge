# Offline body model

The APK packages a modified MakeHuman HM08 mesh under [CC0 1.0](https://github.com/makehumancommunity/makehuman/blob/master/LICENSE.ASSETS.md). The individual OBJ and both target headers explicitly dedicate the assets to CC0. Original credits include Manuel Bastioni, Data Collection AB, Joel Palmius and Jonas Hauquier. No MakeHuman application code, textures, rig or online service is included.

Source assets from [MakeHuman community](https://github.com/makehumancommunity/makehuman/tree/master/makehuman/data), SHA-256

- 3dobjs/base.obj 8e761e6624b8f54536409135d1636da63b32486a90d4897f84e121d144f6fb4c
- targets/macrodetails/caucasian-male-young.target 70e228ba7164737dae664454394536fc5935fa48d333c1a97d77e2dc6eacc5f5
- targets/macrodetails/universal-male-young-maxmuscle-averageweight.target c171ff9cc95e96273beb3e3b1969a01988c2d4982ebc6fe04bf81cf72ee3b295

Only the body group is used. The two target weights are 1 and 0.64. The model has been reposed with softened shoulder and elbow rotations, a narrower stance and mannequin surface smoothing. body.ft stores 13,380 quantized xyz positions and 13,378 indexed quads in big-endian order with two counts, coordinates scaled by 30,000 and unsigned 16-bit indices. Final SHA-256 fd2fa2a42fb709637740c907ef166c9cb497b14dd87ef2600b8833386285918f.

The renderer triangulates each quad, deforms shared vertices using height-normalized local circumference ratios, and recalculates smooth normals. This adult reference is illustrative. It does not estimate regional composition, provide a medical scan, or reproduce an individual's face or precise anatomy.