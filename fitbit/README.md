# Stride Pulse for Fitbit Versa 2

Stride Pulse shows your heart rate on your wrist and sends a fresh reading to Stride approximately every three seconds while sharing is on. The Versa 2 sends readings over Bluetooth to the official Fitbit mobile app. A small program inside that app forwards them over HTTPS to your Stride backend. Android Stride then reads the current value during a run. The watch, phone and relay all need connectivity for the phone display to update.

## Availability for a new Versa 2 install

Checked December 2, 2026. Google ended third-party distribution for Versa 2 on November 28. Previously installed third-party watch apps can continue running. Google also retired the legacy Fitbit OAuth endpoints used by the published developer installer. This project has no verified supported way to install its watch package on a fresh Versa 2. The PC package is in `fitbit/StridePulse.fba`. USB charging and the private relay do not install it. [Google gallery announcement](https://support.google.com/googlehealth/blog/477099339/important-update-to-the-fitbit-app-gallery) · [Google developer notice](https://developers.google.com/health/about)

## Historical developer installation procedure

1. Set up your Versa 2 in the official Fitbit app. On a computer, use a Node/npm installation compatible with the Fitbit SDK CLI and sign in to Fitbit's developer tools with the same account as your phone. The published developer-bridge flow requires internet access, Wi-Fi configured on the watch and a supported account, firmware and region.
2. In the watch's **Settings → Developer Bridge**, connect and wait for **Connected to Server**. On the phone, open the paired Versa 2's **Developer** settings and enable the phone's **Developer Bridge**. Menu placement can vary by Fitbit app version.
3. Download `StridePulse.fba` to your computer. In its directory run `npx --package=@fitbit/sdk-cli@1.7.3 fitbit`. In the resulting Fitbit shell run the three commands below, authorizing the account and selecting your own watch and phone if prompted.

   ```text
   connect device
   connect phone
   install StridePulse.fba
   ```

4. Grant heart rate and internet access. On the phone, look under the paired device's **Developer → Sideloaded Apps → Stride Pulse → Settings**. Enter your HTTPS relay origin and the dedicated Fitbit write token. The origin should be a hostname, with an optional port and no path. Save each field. The watch package includes both the settings page and the mobile companion.

[Fitbit device and account setup](https://dev.fitbit.com/getting-started/) · [Fitbit CLI and installation](https://dev.fitbit.com/build/guides/command-line-interface/)

## Connect to Stride and try a run

1. Run the included Stride backend behind HTTPS at an address reachable from your phone. Configure separate random secrets of at least 32 characters for `DEVICE_TOKEN` and `FITBIT_WRITE_TOKEN`. Give the Fitbit settings page only the write token. Stride's Fitbit relay works independently of OpenAI billing and credentials. The backend holds the latest sample in memory for up to 15 seconds.
2. In Android Stride settings enter the same HTTPS address and the device token, enable **Show Versa 2 heart rate**, and save. Enable automatic time on the phone and sync the watch before the run.
3. Open **Stride Pulse** on the watch and tap **Start sharing**. Wait for a BPM value and **Relay connected**. Start a run in Android Stride and check that BPM appears. Keep Stride Pulse open on the watch and keep the paired phone nearby. The app disables the normal watch inactivity timeout while sharing.
4. Tap **Stop sharing** on the watch when finished. Watch sharing is controlled independently of Android's workout start, pause and finish buttons. Removing the watch, losing Bluetooth or ending watch sharing allows the last phone reading to expire. To remove the package, use the official Fitbit app's sideloaded-app menu.

If the wrist shows BPM but Android has none, check the status on the watch. **Open Fitbit on phone** means the watch lacks a connection to its Fitbit mobile companion. **Set up in Fitbit app** means a relay origin or token is missing or invalid. **Check write token** means the backend denied the upload. **Relay unreachable** means the phone could not complete an upload. **Reopen Fitbit on phone** means two network calls timed out and remain unresolved. Relaunching the companion clears those calls. A successful upload confirms the relay accepted a request. The Android run screen confirms the phone received a fresh reading.

## Build and verify from source

From the repository's `fitbit/` directory, run the following with Node.js, npm and the system `unzip` command installed.

```sh
npm ci
npm run build
FITBIT_BUNDLE=build/app.fba node --test test/bundle.test.mjs
```

The release file is `StridePulse.fba`. Its SHA-256 digest is `82a9000997d9bb668745318a3f871be186a3fbaed0088787ff45a233e0975aa4`. The Fitbit SDK gives each rebuild its own build ID. Run `node --test test/bundle.test.mjs` without the environment variable to test the included release file.

The SDK 4.3.2 build completed for the 300 × 300 Versa 2 target (`mira`), mobile companion and settings. The release passed archive integrity checks. The integration tests execute the packaged watch and companion JavaScript with simulated sensor, messaging, UI and timer APIs. A real local HTTP Stride backend accepted the uploaded sample and returned the same BPM and timestamp to a client with the Android credential. Tests also exercised opt-in, stop, disconnect, delayed samples, endpoint validation, hung uploads and suppression of late replies.

Real Fitbit account installation, wrist readings, BLE reliability, cellular HTTPS, screen-off delivery, and battery use still need a paired watch and phone field test.
