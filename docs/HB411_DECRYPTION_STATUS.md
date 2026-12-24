# HB-411 decryption integration status (Build 21)

## Confirmed from the 91.05 kg test
- 77 BLE advertisements were received, so scanning works.
- Every recorded advertisement has the same bytes, including the candidate encrypted segment `8A3EFE5E18362ED4A2`.
- No weight was decrypted; the displayed 91.05 kg is the scale-screen reference, **not** an app result.
- The diagnostic result cannot prove that the repeated advertisement contains a fresh weight measurement.

## SDK provenance and licensing
- Elink's own [AILinkSDKRepositoryAndroid](https://github.com/elinkthings/AILinkSDKRepositoryAndroid) has a [2023 MIT LICENSE](https://github.com/elinkthings/AILinkSDKRepositoryAndroid/blob/master/LICENSE). Its tree contains `AILinkBleLibrary.jar`, `AILinkUtils.jar` and `libAILinkBle-lib.so` for Android ABIs.
- The required `com.pinwang.ailinkble.AiLinkPwdUtil.decryptLingYang(byte[])` implementation has **not** been verified in those officially licensed files. Do not confuse `AILinkBleLibrary.jar` with `AILinkSecretAndroid.jar`.
- [LocalScale](https://github.com/anxkhn/localscale) distributes `AILinkSecretAndroid.jar` and uses `AiLinkPwdUtil.decryptLingYang`; LocalScale's MIT license does not automatically establish redistribution rights for separate third-party binaries.
- **No proprietary decryption binaries have been copied into this repository.** Obtain an appropriate permission/license or independently implement and verify the algorithm before distribution.

## Next integration steps
1. Establish a licensed source for the LingYang decryptor, including its native dependencies if any.
2. Include the JAR in `app/libs/` and native libraries in `app/src/main/jniLibs/<abi>/`, if the chosen SDK requires them. Configure Gradle's `fileTree` dependencies and verify Android packaging.
3. Check the SDK method's exact package, signature, and static/instance semantics. The current decoder uses reflection against `com.pinwang.ailinkble.AiLinkPwdUtil.decryptLingYang(byte[])`.
4. Run a unit/instrumented test with known ciphertext and independently verified plaintext, then compare the stable decoded reading with the scale display. Do not assume the 91.05 kg report is a decryption test vector.
5. Only after a valid stable reading, add Health Connect `WeightRecord` write with user permission and duplicate prevention.

The decoder now reports SDK class absence separately from decryption/validation failure. A successful GitHub Actions APK build only proves compilation, **not** weight decoding.
