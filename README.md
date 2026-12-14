# Work Timer

An Android app that records work hours through manual check-in/check-out or an optional workplace geofence.

## Implemented rules

- Manual check-in and check-out can be used as many times as needed.
- With automatic location enabled, entering the workplace starts the timer and leaving pauses it.
- The main screen shows whether automatic location is off, waiting for permission, determining the area, inside the work area, or outside the work area.
- A manual check-out while inside the workplace overrides the geofence. Automatic tracking resumes only after the user exits and enters again.
- Automatic location is optional and disabled by default.
- Sessions that cross midnight are split. The new day starts at zero and continues counting if the session remained active.
- The daily goal is set per weekday (0 = day off).
- Android sends one sound and vibration alert when the daily goal is reached. With **Alarms & reminders** allowed, the alert is exact; otherwise Android may delay it.
- An optional break reminder fires after a set time without a pause.
- While the timer runs, an ongoing notification shows today's total and a **Check out** action.
- A Quick Settings tile checks in or out with one tap.
- A home-screen widget shows today's total (counting live), the status, the overtime balance and a check-in/out button.

## History and overtime balance

- The **History** tab lists every logged day with its total and its difference to that day's goal, grouped by month, plus week and month totals.
- Any day can be edited: add, change or delete sessions. Today's active session keeps running and is not editable.
- The overtime balance counts closed days (before today) that have recorded work: worked time minus that day's goal. Days without work do not count, so a day off is entered as a discount.
- **Add / discount** records a manual adjustment: add overtime, discount time off, or discount a full day off (that weekday's goal).
- **Set balance** sets the balance before today, for example to carry over an existing balance. Earlier days and adjustments made before it stop counting.
- After updating from an older version, every weekday starts with the old single goal. Set weekend goals to 0 in Settings if weekends are days off.
- **Export CSV** shares all sessions and adjustments as a CSV file.
- **Reset today** waits five seconds with an undo option before deleting today's sessions.
- Geofences and alarms are restored after a reboot or app update.

## Technology

- Web interface packaged with Capacitor 8.
- Native Android integration in Java.
- Google Play Services Location for event-driven geofencing rather than continuous GPS polling.
- `AlarmManager`, `BroadcastReceiver`, and Android notifications for daily goals and midnight rollover.
- Local data stored in `SharedPreferences` and separated by the device's local date.

## Location and battery behavior

The app registers one circular geofence with Google Play Services and waits for Android to deliver entry and exit events. It does not run a foreground location service and does not continuously request GPS coordinates.

The geofence uses a two-minute best-effort responsiveness as a compromise between timely work-time tracking and battery consumption. Android may delay background transitions further when the device is idle or applying battery restrictions.

A radius below 100 meters is not accepted. A radius between 100 and 200 meters is recommended because it is more reliable with Wi-Fi and cellular positioning and generally requires less power than a very small boundary.

The **Use current location as workplace** action requests one high-accuracy position only when the user taps the button.

## Set up the project

Requirements: Node.js, Android Studio, Android SDK, and a JDK compatible with Capacitor 8.

```bash
npm install
npm run test:web
npm run android:sync
npm run android:open
```

The `android/` directory is already versioned. Do not run `npm run android:add` when it already exists.

## Configure permissions on a device

1. Open **Settings** in the app.
2. Set the daily goal.
3. Enable automatic location only when workplace-based tracking is wanted.
4. Select precise location when Android asks for location permission.
5. Tap **Configure permissions** again and select **Allow all the time** in Android settings.
6. Tap **Use current location as workplace** or enter the coordinates and radius manually.
7. Save the settings.

## Build a debug APK

In Android Studio, use **Build > Build APK(s)**. From the command line:

```bash
cd android
./gradlew assembleDebug
```

The APK is created in `android/app/build/outputs/apk/debug/`.

## Signing

GitHub Actions signs every APK with one fixed key stored in the repository secrets `WORKTIMER_KEYSTORE_BASE64`, `WORKTIMER_KEYSTORE_PASSWORD` and `WORKTIMER_KEY_ALIAS`. Android installs a new APK as an update only when it is signed with the same key as the installed app. Keep a backup of the keystore: if it is lost, the next update requires uninstalling the app, which deletes its data. APKs built locally in Android Studio use your own debug key and cannot update the CI build.

## Google Play release

Before publishing, replace the default icon and splash screen, configure release signing, build a signed Android App Bundle, add an in-app background-location disclosure and privacy-policy link, and complete Google Play's background-location declaration.
