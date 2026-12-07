# GarageAid on Google Play

App name: **GarageAid**. Application ID/package name: **`com.bluegrain.garageaid`**.
The app targets Android 16 (API 36), as required for new Play submissions in December 2026 ([target API policy](https://support.google.com/googleplay/android-developer/answer/11926878)). The spoken helper name is a separate first-run setting. The default is **Garage Aid**.

## Recommended: Play App Signing

1. Create GarageAid in Play Console and complete the developer identity verification requested for your account.
2. In Android Studio, open `android/`. Select **Build → Generate Signed App Bundle / APK → Android App Bundle** and choose the `app` module.
3. Create an upload keystore outside this repository, or create one in a terminal using the command below. Select alias `garageaid-upload`. Keep passwords out of source control and chat.
4. Build the **release** bundle. Upload the signed `.aab` to an internal testing release. A raw `bundleRelease` build from this repository is unsigned until you provide signing credentials.
5. Enroll in **Play App Signing** and let Google generate the app signing key, unless you need the same signing identity across multiple stores. Google signs delivered APKs; your upload key only authenticates uploads.
6. In **Test and release → Setup → App signing** (or the app integrity page shown by your Console), copy the **app signing certificate SHA-256** for services that verify the installed app. The upload certificate fingerprint is different and is not the delivered app's fingerprint.

Create an upload key interactively:

```bash
mkdir -p "$HOME/.android-keys"
chmod 700 "$HOME/.android-keys"
keytool -genkeypair -v \
  -keystore "$HOME/.android-keys/garageaid-upload.jks" \
  -storetype JKS -alias garageaid-upload \
  -keyalg RSA -keysize 3072 -sigalg SHA256withRSA -validity 10000
chmod 600 "$HOME/.android-keys/garageaid-upload.jks"
```

Back up the keystore and its passwords securely. Do not add private keystores to the repository. Read its public certificate fingerprint with:

```bash
keytool -list -v \
  -keystore "$HOME/.android-keys/garageaid-upload.jks" \
  -alias garageaid-upload
```

## Android developer verification and package registration

Check **Android developer verification → Package names** in Play Console. Eligible Play apps can be registered automatically after account verification; use the status displayed for this exact package. If registering a package manually, follow **Register package name → Add key** and provide the SHA-256 fingerprint of the certificate that will sign delivered APKs. For Play App Signing, obtain that certificate from Play Console, rather than substituting your upload certificate.

For an existing package, Console can require proof of private-key possession. Download its exact instructions/snippet, place it at `android/app/src/main/assets/adi-registration.properties`, build the verification APK, and sign it with the corresponding eligible key. Upload that APK as requested. The snippet is specific to the registration; do not invent it or reuse another app's file. Remove the temporary snippet after verification. If Google holds the app signing key, follow the Play-managed verification route instead of trying to sign locally with it.

For a new package that asks for a key before a Play app signing identity exists, first decide whether Google or you will hold the delivery signing key. Register the certificate for that chosen identity and follow Console's instructions; registering a local upload key does not make it Google's app signing key. Package availability is established by Console registration, not by a source-code rename or domain search.

Inspect an APK certificate with Android SDK build tools:

```bash
apksigner verify --print-certs path/to/garageaid.apk
```

GitHub `garageaid-*-preview.apk` builds use the Android debug signing identity for sideload testing. They are not Play production builds or proof of ownership of a production signing key. Public release builds embed no server URL or access token; configure your server in the app. Changing the package from `dev.bob.assistant` creates a separate Android app and cannot update the old package or automatically read its private data.

Future [automatic signed releases](releases.md) provide `garageaid-VERSION.apk`
and `garageaid-VERSION.aab` signed with the key in the GitHub Actions `release`
environment. Their certificate must match the identity configured in Play
Console. The separately re-signed `garageaid-0.8.0-production-key-preview.apk` remains a
debuggable preview. Ownership-proof uploads still require the Console snippet.

Official instructions: [Sign your app](https://developer.android.com/studio/publish/app-signing), [register package names](https://support.google.com/googleplay/android-developer/answer/16761053?hl=en), [certificate fingerprints](https://support.google.com/googleplay/android-developer/answer/16641489), and [automatic registration](https://support.google.com/googleplay/android-developer/answer/16984799?hl=en).
