# private-app-store

A small Android app store for you and your friends. GitHub Releases is the backend:
every app is a GitHub repo, every version is a release with an `.apk` attached.

## How it works

1. [`catalog.json`](catalog.json) lists the apps in the store (name, package name, repo).
2. The **Release index** workflow ([`index.yml`](.github/workflows/index.yml)) looks up each
   app's **latest release** (first `.apk` asset) and the store's own, and publishes them as
   `index.json` on the `index` branch. It runs every 15 minutes, when `catalog.json` changes,
   after each store release, and on demand.
3. The store app reads `catalog.json` and `index.json` from raw.githubusercontent.com: two
   requests per refresh, neither counted against the GitHub API limit. Only an app the index
   doesn't list yet (just added to the catalog) is looked up through the GitHub API directly.
4. It keeps the last copy of both files it downloaded. When a refresh fails (offline, rate
   limited), it shows the saved list with a note instead of an empty screen.
5. It compares the release tag (`v1.2.0` → `1.2.0`) with the installed app's
   `versionName`, and shows **Install**, **Update** or **Open**.
6. Tapping an app opens its page: full release notes, versions and size, Install / Update /
   Open, and a link to its releases on GitHub. The page asks GitHub about that one app
   directly (one API call, at most every 5 minutes per app), so it can show a release the
   index hasn't picked up yet. If that call fails it says so and shows the index's version.
   A newer release found this way is saved for a day and used everywhere the list is read
   (the list, the background update check and the AI agent tools), so they all agree. The
   agent tools `app_details` and `install_update` run the same direct check for the app asked about.
   An update started by `install_update` shows one notification that changes in place: the download's
   progress bar, percentage and size (an Android 16 Live Update where the phone allows it), then
   "Downloaded" or "Couldn't download", then "Tap to install" if Android's screen didn't open by itself.
   Downloads keep running after you leave the store (a foreground service with a progress
   notification), and a dropped connection is picked up where it stopped.
   If you leave the store while an app downloads, Android won't let it open the install screen,
   so the store posts a "Tap to install" notification and the app's row gets an **Install**
   button. A failed install stays on the row with the reason and **Retry**. A tab with updates
   shows their count.
7. Install downloads the APK, checks it against the SHA-256 GitHub published for that file (a
   corrupted or swapped download is refused and deleted), and hands it to Android's package
   installer, which shows the normal system confirmation. **Silent updates** (About, off by
   default, experimental) asks Android 12+ to skip that screen for updates of apps the store
   installed. Phones that refuse it (Xiaomi's HyperOS aborts the install) get the normal screen
   instead, and the switch turns itself off.

### The home screen

The list is grouped by what needs doing: **Updates** (the store itself first, when it has a newer
version, then installed apps with an update this phone can run), **Installed**, and **Not
installed**. Each app is one compact row: icon, name, one line that matters now (for an update
"0.11.0 → 0.12.0 · 15.7 MB" and the first line of the release notes; "Up to date" with a tick; the
description for an app not installed; "Requires Android 15 or newer" when the phone is too old) and
one button on the right (**Update**, **Install**, **Open**). An app's page keeps its main button
pinned to the bottom, with **Open** beside **Update**, and the app's icon travels from its row to
the page and back. Test builds carry an amber
**Pre-release** tag. Pull down to refresh; under the title it says when the list was last read
("Checked 4 min ago"). The **i** button opens About. The colours are fixed (light and dark) instead
of following the wallpaper.

### Downloads, Update all, cancel and retry

While an app downloads, its row shows the step in words (Downloading, with how much of the file is
done and a percentage; Installing, while Android asks you to confirm), a bar, and a cancel button.
Cancelling stops the download and deletes the partly downloaded file. If a download fails (no
network, or a file that doesn't match its checksum), the row stays one line ("No space · Details")
with **Retry**; tapping it opens a sheet with the whole reason, **Retry** and **Dismiss**.

When two or more apps have updates, **Update all** appears pinned to the bottom of the screen. It goes
through them one after another: it downloads an app, installs it (Android asks you to confirm,
unless silent updates are on and allowed), and only then does the next one start. **Cancel all** stops the one running and drops the rest, and
**Cancel** on one app takes just that app out. The store's own update isn't part of Update all,
because installing it restarts the store.

### Store updates

The **i** button at the top right opens **About**. The About page shows the
store's version and has a **Check for update** button that asks GitHub directly (one request)
whether there is a newer store, and says what it found, including when it checked. This skips the
release index, which can lag a few minutes. A newer release also shows as the first row under Updates
and an **Update store** button on the About page.

The About page has the store's icon and version, an **Updates** card (the **Update store** button
when a newer store exists, else the result of the last check and **Check for update**), and links to
the store's releases and source. Status: implemented; the link addresses have unit tests, the layout
does not and has not been checked on a device.

On every launch and refresh, the store also checks this repo's latest release. This check
is separate from loading the app list, so a broken catalog or app repo never hides a store
update. If its
tag is newer than the installed store, the store appears as the first row under **Updates** with
the first line of its release notes and an **Update** button. Android closes the
store while it installs the new version; open it again afterwards.

The store does not need to be in `catalog.json` for this.

### Background update notifications

About every 6 hours (when the phone is online), the store checks in the background for
updates to the store and to any installed app. If it finds a version it hasn't told you
about yet, it posts one notification listing them; tapping it opens the store. The same
update is not notified twice.

On Android 13+ the store asks for notification permission on first launch. If you
decline, the check still runs but stays silent; you can turn it on later in the phone's
app settings. Android may delay the check on battery saver or if the store hasn't been
opened in a long time.

## Installing the store (first time)

1. Open the latest release: <https://github.com/aman-dhakar-191/private-app-store/releases/latest>
2. Download the `.apk` on your phone and open it. Android will ask you to allow
   installing from your browser; allow it.
3. Open **App Store**. Until it's allowed to install apps, an **Allow installing apps** card
   sits at the top: tap **Allow**, turn on *Allow from this source*, and go back. Android
   doesn't let apps switch this on themselves.

Send your friends the same link.

## Adding an app

Add an entry to `catalog.json` and push to `main`. Friends see it on their next refresh.

```json
{
  "name": "My Notes",
  "package": "com.example.notes",
  "repo": "aman-dhakar-191/notes",
  "description": "Simple notes app.",
  "minSdk": 26
}
```

- `minSdk` (optional) is the app's `minSdk`. On phones with an older Android version the
  store shows "Needs Android X+" instead of an Install button that would only fail.
- `"audience": "insider"` (optional) hides the app everywhere in the store (list, app page, update
  checks and the AI agent tools) unless **Show insider apps** is on. That switch is off by default and
  appears in About after tapping the version number 7 times. It only tidies the store's screens:
  the catalog and the app's releases stay public, so don't rely on it to keep anything secret.
  Store versions from before this field still list the app.
- `screenshots` (optional) is a list of pictures shown on the app's page: paths in this repo
  (for example `screenshots/com.example.app/1.png`) or `https://` addresses. See
  [Screenshots and version history](#screenshots-and-version-history).
- `icon` (optional) is where the app's icon comes from when it isn't installed. See
  [Icons and descriptions](#icons-and-descriptions).

The app's repo must follow the rules in [docs/publishing-an-app.md](docs/publishing-an-app.md).
That page also has a ready-made GitHub Actions workflow you can copy into each app's repo.

### Icons and descriptions

- **Installed apps** always show their own icon (Android gives it to the store), so nothing has to
  be set up.
- **Apps that aren't installed yet** show `icons/<package name>.png` from this repo (for example
  `icons/io.github.amandhakar.documents.png`), if the file exists. A square PNG of about 256 px is
  right; the store rounds the corners. To use a different place, set `"icon"` in the catalog entry
  to an `https://` address, or to a path inside this repo. Other kinds of address are ignored.
- With no icon at all, the app is listed without one, as before.

### Screenshots and version history

- **Screenshots** are only shown when the catalog entry lists them, e.g.
  `"screenshots": ["screenshots/com.example.app/1.png"]`. Paths are read from this repo like icons;
  `https://` addresses are used as they are; anything else (`http://`, empty) is skipped. Pictures
  are shrunk to about 1280 px, files over 5 MB are ignored, and they are kept for a day.
- **Version history** is on each app's page behind "Show version history". It reads that repo's
  last releases from GitHub (one request, only when tapped) and lists up to 10 versions, newest
  first, with dates and notes. Drafts are left out, and pre-releases are only listed for apps
  published as pre-releases.
- Status: implemented; the helpers (address, sizing, history selection) have unit tests. The screen
  itself has not been checked on a device.
- **The app page** has a centred icon, the name and package, a tag (Update available, Up to date, or
  Needs a newer Android) and a Pre-release tag for test builds. Under it is one large button
  (Install, Update, Open, or why it can't be installed; Open stays as a second button beside an
  update), then a strip with the version, download size and lowest Android version, the
  description, screenshots, "What's new" and the version history as a timeline. A test build also
  gets an amber note. The colours are the fixed scheme from the home screen. Status: implemented;
  the facts strip and tag choice (`AppFacts`, `PageStatus`) have unit tests, the layout does not and
  has not been checked on a device.
- The text under the name on the home screen is the catalog `description`; the line below it says
  whether the app is installed and up to date, or what the update is.
- Release notes are shown as plain text: markdown marks are removed, and GitHub's generated
  "What's Changed" list, "New Contributors" and "Full Changelog" link are left out when you wrote a
  note yourself. Write a short note in the release description for the best result.

### Pre-release apps

Apps published only as GitHub **pre-releases** go in the `prereleaseApps` list instead. They
appear in a separate **Pre-release** section at the bottom of the store.

```json
"prereleaseApps": [
  {
    "name": "Passkey Demo",
    "package": "io.github.amandhakar.passkeydemo",
    "repo": "aman-dhakar-191/passkey-provider-android",
    "tagPrefix": "demo-v",
    "minSdk": 34
  }
]
```

- `tagPrefix` picks this app's releases when a repo publishes several apps: the store takes
  the highest version among releases whose tag starts with it (`demo-v1.0.2` → `1.0.2`),
  pre-releases included.
- `"testBuild": false` hides the **Pre-release** tag, for a finished build that is published as a
  GitHub pre-release only so it stays apart from the repo's latest release (Lumora Stable).
- Keep these out of `apps`. Store versions older than 0.2.0 only read `apps` and would use
  the repo's latest normal release there, which may be a different app.

### Experimental apps

Add `"experimental": true` to any catalog entry (in `apps` or `prereleaseApps`) to move it out of
the main list into the store's **Experimental** tab:

```json
{
  "name": "Crypto Lab",
  "package": "io.github.amandhakar.cryptolab",
  "repo": "aman-dhakar-191/passkey-provider-android",
  "tagPrefix": "cryptolab-v",
  "experimental": true
}
```

- The home screen gets an **Apps** / **Experimental** tab row. It only appears when at least one
  entry is experimental; with none, the store looks as before.
- The Experimental tab starts with an amber warning that these are early builds. Each app's page
  repeats it and carries an **Experimental** tag.
- Tapping **Install** on an experimental app that isn't on the phone asks "Install experimental
  app?" first. Updates to an app that is already installed don't ask again.
- **Update all** only covers the tab it is pressed in, so the Apps tab never installs an
  experimental build. The store's own update is shown on the Apps tab only.
- `experimental` and `prereleaseApps` are independent: experimental says where the app is listed
  and warns; `prereleaseApps` (with `tagPrefix`) says where its releases come from. Store versions
  without this feature ignore the flag and list the app with the others.
- Status: implemented; the tab and warning logic (`HomeTabs`) has unit tests. The layout and the
  dialog have not been built or checked on a device.

## Releasing the store itself

### One-time setup: a signing key

Android only installs an update if it is signed with the **same key** as the installed
copy. Make one key and keep it forever (losing it means everyone has to uninstall and
reinstall).

```sh
keytool -genkeypair -v -keystore release.jks -alias appstore \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.jks   # copy the output
```

In this repo on GitHub, go to **Settings → Secrets and variables → Actions** and add:

| Secret | Value |
| --- | --- |
| `KEYSTORE_BASE64` | the base64 output above |
| `KEYSTORE_PASSWORD` | the keystore password |
| `KEY_ALIAS` | `appstore` (or whatever alias you chose) |
| `KEY_PASSWORD` | the key password |

Back up `release.jks` and its passwords somewhere safe. Never commit it.

### Each release

1. Go to **Actions → Release → Run workflow** (works from the phone too).
2. Pick what to increase:
   - **patch** for fixes: `1.4.2` → `1.4.3`
   - **minor** for new features: `1.4.2` → `1.5.0`
   - **major** for big changes: `1.4.2` → `2.0.0`
3. Optionally write what changed, then **Run workflow**.

It finds the latest `vX.Y.Z` tag, builds the APK signed with your key, and publishes the
GitHub release (creating the tag). The first release starts from `0.0.0`, so pick **minor**
to get `0.1.0`. A few minutes later, the store shows the update banner and phones get the
update notification.

`versionCode` is derived from the version (`major × 1000000 + minor × 1000 + patch`), so it
always goes up with the version. Minor and patch must stay below 1000.

Builds on pull requests and `main` (the [Android workflow](.github/workflows/android.yml))
are only test builds: not signed with your key, and kept as a workflow artifact.

## Limits

- **Public repos only.** The store calls GitHub without a login, so it can't see private
  repos. Supporting private repos would mean putting a GitHub token on every friend's
  phone.
- **New releases take up to ~20 minutes to show:** up to 15 minutes until the index
  workflow's next run (GitHub sometimes runs scheduled workflows late), plus a few minutes
  of caching on raw.githubusercontent.com. An app's release can refresh the index at once:
  see [docs/publishing-an-app.md](docs/publishing-an-app.md).
- **GitHub rate limit:** the API allows 60 calls per hour per network without a login, and
  phones on mobile data often share one network address with many others. Store versions
  before the release index used one call per app on every refresh and could hit it; now
  only apps missing from the index use the API.
- **Scheduled workflows pause** after 60 days without activity in a public repo. If the
  index stops updating, run **Actions → Release index → Run workflow** (or push anything).
- **Only launchable apps** are detected as installed (apps with a launcher icon).
- **Checksums need GitHub's digest.** A release whose files GitHub gave no checksum for (older
  uploads) is installed without that check; Android still refuses an update signed with a
  different key. The checksum protects against a corrupted or tampered download, not against a
  release someone with access to the repo published on purpose.

## Building locally

Needs JDK 17 and the Android SDK (Android Studio installs both).

```sh
./gradlew assembleDebug
```
