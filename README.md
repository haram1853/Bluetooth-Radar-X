# Bluetooth Radar X

Android BLE device finder for Samsung Galaxy A55 and other Android 8.0+ devices. No root required.

## Features
- Scan nearby BLE advertisements and list devices by signal strength (RSSI).
- Select a device and monitor its smoothed signal trend.
- Proximity mode: guides you using signal changes (closer / farther / steady).
- Compass-assisted sweep: rotate slowly through a full turn while the app samples RSSI by heading. The strongest sector gives a rough bearing estimate.
- Automatic mode selection: compass sweep is used when calibration exists and the required sensors are available; otherwise the app falls back to proximity mode.
- Material 3 dark interface with radar visualization.

## Important limitations
Ordinary BLE RSSI does not contain a true direction or distance measurement. Walls, reflections, antenna orientation, and the user's body can change signal strength. The compass-assisted sweep is only a rough estimate based on measurements taken while rotating; it is not Bluetooth AoA/AoD or precision tracking. Accurate Bluetooth Direction Finding requires compatible hardware and platform support. This app does not claim otherwise.

The app scans BLE advertisements; it does not pair with or connect to devices. Devices that do not advertise BLE will not appear.

## Build
Open this repository in Android Studio (Hedgehog or newer), sync Gradle, then run the app configuration.

A debug APK is also built automatically by GitHub Actions on every push to main. Download it from the workflow run's Artifacts section.

## Permissions
Android 12+: Nearby devices / Bluetooth scan permission.
Android 11 and lower: location permission is required by Android for BLE scanning.
