# Anthropometric reference comparison

FitTrack's **Reference** tab uses a BMI-22 illustrative comparison weight,
`22 * (height_cm / 100)^2`, not the current scale reading. This is not
a medically prescribed goal. Where adequate data support exists, regional
anthropometric dimensions are estimated from measured ANSUR II adult participants,
not copied from artist sculpt geometry. The model is a generic educational
surface, not a scan or an exact geometry/measurement prediction.

## Provenance and protocol

- [U.S. Army ANSUR II anthropometric database](https://ph.health.mil/topics/workplacehealth/ergo/Pages/Anthropometric-Database.aspx).
- [Army public release announcement](https://www.army.mil/article/188601/for_good_measure_natick_releases_raw_data_from_army_wide_anthropometric_survey).
- Source CSV mirrors: public ANSUR II male and female tables, Git blobs
  `3ab1d2e7791ca410ebeb0e37109dbaf6089bcd5d` and
  `c0e8ad6668f006281aa6c7ec93084038cfb6692d` respectively.
  Exact verified public CSV mirror: [male](https://github.com/jocimarcan/antopometric-database/blob/master/ANSUR_II_MALE_Public.csv), [female](https://github.com/jocimarcan/antopometric-database/blob/master/ANSUR_II_FEMALE_Public.csv).
  Only aggregate regression coefficients/support counts are distributed here.
- [ANSUR II technical report](https://dacowits.defense.gov/LinkClick.aspx?fileticket=EbsKcm6A10U%3D&portalid=48).
- Height and anthropometric dimensions converted mm to cm; measured weightkg divided by
  ten. Male and female models trained separately; screening eligibility
  requires age 20–60, plausible dimension/weight ranges, measured BMI
  18.5–<30; 2773 male and 1633 female eligible records.
- Deterministic 80/20 split: unsigned 32-bit multiplicative subject ID hash
  `(subjectid * 2654435761 mod 2^32) % 5 == 0` held out. Applied ordinary
  least squares vs. `[1, (age-30)/10, (height_cm-170)/10, (weight_kg-70)/10]`.
  Training/test counts male 2215/558; female 1335/298. Residual bands are
  empirical held-out 5th–95th percentiles for BMI 20–24, not confidence intervals
  for a person. The BMI 20–24 held-out subsets contain 123 male and 104 female records.
  The reported MAE is computed on that same subset. Runtime restricts age 20–50 and height to supported grid,
  requires nearby sample count >=10. Unsupported profiles display unavailable.
- Upper arm is flexed biceps, chest is deep-inspiration circumference,
  waist is at the navel, thigh is a single thigh. Tape technique and
  population differ. These U.S. Army data are not a representative Indian
  civilian clinical standard. Never infer a medical ideal or compare these
  estimates directly to current measurements unless measurement methods match.

## Additional region comparisons

The same measured files, eligibility, sex-specific OLS, deterministic holdout,
and BMI20–24 residual error procedure were used for five additional dimensions.
The original eight regression rows and support grid are unchanged. All five
additional measured columns contained finite positive values in both full
public tables. The protocols are not interchangeable:

| Region | ANSUR II column / measurement | Male holdout MAE (cm) | Female holdout MAE (cm) |
|---|---|---:|---:|
| Shoulders | `shouldercircumference`, girth around both shoulders at the deltoid landmarks | 2.24 | 2.10 |
| Forearm | `forearmcircumferenceflexed`, flexed right forearm girth | 0.93 | 0.80 |
| Back | `interscyeii`, back breadth between right and left midscye landmarks | 1.82 | 1.68 |
| Hand | `handlength`, hand length | 0.65 | 0.60 |
| Foot | `footlength`, foot length | 0.67 | 0.72 |

These illustrative comparisons are not medical ideals or predictions of exact
body dimensions. There is no head estimate. None of these five dimensions is
passed to the existing perimeter-based geometry deformation; it is not valid
to substitute breadth or length for girth, and the existing geometry does not
implement matching shoulder/forearm protocols.

The model fitting uses an athletic reference template as starting geometry;
the estimated perimeters are the targets for the existing illustrative local
geometry adjustment. Current and Previous still use saved tape exclusively.
Actual private artist pack remains user-imported and is never bundled or
redistributed by this repository.
