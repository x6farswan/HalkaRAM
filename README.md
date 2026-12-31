# HalkaRAM — Step 1

## Project structure

```text
HalkaRAM/
├── .github/workflows/build.yml       # Signed APK build on GitHub Actions
├── app/
│   ├── build.gradle.kts              # App identity, API levels, Shizuku dependencies
│   └── src/main/
│       ├── AndroidManifest.xml       # API 30 permissions and Shizuku provider
│       ├── aidl/.../IRamUserService.aidl
│       ├── java/com/halkaram/manager/
│       │   ├── MainActivity.kt       # Shizuku state, live RAM and diagnostic log
│       │   └── shizuku/RamUserService.kt
│       └── res/                      # XML screen and dark theme
├── build.gradle.kts
├── gradle.properties
└── settings.gradle.kts
```

Step 1 is deliberately read-only toward other apps. It reads `/proc/meminfo`, runs `dumpsys meminfo` from the official Shizuku UserService, and displays today's per-app foreground usage. It requests Shizuku permission, checks that the UserService is UID 2000 (`shell`), and records each initial grant command's output and exit code. This step does not kill, force-stop, disable, or otherwise control apps.

The initial Shizuku-authorized commands are:

```text
pm grant com.halkaram.manager android.permission.PACKAGE_USAGE_STATS
pm grant com.halkaram.manager android.permission.WRITE_SECURE_SETTINGS
pm grant com.halkaram.manager android.permission.DUMP
appops set com.halkaram.manager GET_USAGE_STATS allow
```

If a grant fails on MIUI 12.5, enable **Developer options → USB debugging (Security settings)**, restart Shizuku, then reconnect HalkaRAM. The exact command, stdout/stderr, and exit code are visible in the app's Logs panel.

## Build a persistent signing key in Termux

Install a JDK in Termux, then generate the key once:

```sh
pkg update
pkg install openjdk-17
keytool -genkeypair -v -keystore "$HOME/halkaram-release.jks" -storetype JKS -alias halkaram -keyalg RSA -keysize 2048 -validity 10000
```

Keep `halkaram-release.jks`, the keystore password, key alias, and key password in a private backup. Losing the key means future APK updates cannot update an installation signed with this key. Do not commit the keystore or passwords to the repository.

Encode the keystore in Termux and paste the output directly into the GitHub repository's **Settings → Secrets and variables → Actions → New repository secret**:

```sh
base64 -w 0 "$HOME/halkaram-release.jks"
```

Create these four Actions secrets (the keystore secret is the complete one-line Base64 output):

```text
ANDROID_KEYSTORE_BASE64
ANDROID_KEYSTORE_PASSWORD
ANDROID_KEY_ALIAS
ANDROID_KEY_PASSWORD
```

Do not post the Base64 string in an issue, chat, source file, or workflow log; Base64 does not encrypt the key. Store the key safely on the phone and keep a separate private backup.

## Build and download

Push this project to a GitHub repository, open a pull request to `main`, or open **Actions → Build signed APK → Run workflow** and select your feature branch. The workflow runs on pushes to every branch and pull requests to `main`. It installs Gradle 8.7 and Android 35 SDK packages, builds a debug APK on every run, and builds a release APK only when all four signing secrets are set. Without secrets, the run still validates the app and publishes `HalkaRAM-debug`; with secrets, it also publishes `HalkaRAM-release`, signed with the same stored keystore. Download the artifact from that workflow run's **Artifacts** section; install `app-debug.apk` for testing, or `app-release.apk` for the persistent signed build.

### Push the project from Termux and open a PR

Download the provided `HalkaRAM-step1.tar.gz` archive to the phone's Downloads folder. In Termux:

```sh
pkg install git gh
termux-setup-storage
gh auth login --hostname github.com --git-protocol https --web
gh auth setup-git
git clone https://github.com/x6farswan/HalkaRAM.git "$HOME/HalkaRAM"
cd "$HOME/HalkaRAM"
git switch -c feature/step1-shizuku-ram
tar -xzf "$HOME/storage/downloads/HalkaRAM-step1.tar.gz" -C .
git config user.name "x6farswan"
git config user.email "$(gh api user --jq '"\(.id)+\(.login)@users.noreply.github.com"')"
git add -A
git commit -m "Add HalkaRAM Step 1"
git push -u origin feature/step1-shizuku-ram
gh pr create --base main --head feature/step1-shizuku-ram --title "Add HalkaRAM Step 1" --body "Add the Shizuku UserService connection, live RAM dashboard, diagnostic logging, and signed APK workflow."
```

If GitHub says the repository's default branch is not `main`, check it with `gh repo view --json defaultBranchRef` and use that name for `--base`. After pushing, the Actions run starts on the branch; open **Actions → Build signed APK → feature/step1-shizuku-ram** to follow it.

## MIUI 12.5 device test

1. Install the official Shizuku app. In Developer options enable **Wireless debugging**; start Shizuku using its on-device pairing instructions. Shizuku started with wireless debugging must be restarted after a reboot on this non-root device.
2. Open HalkaRAM and tap **Shizuku connect / permission**. Allow the request. The status must report **Connected · shell UID 2000**; a different UID is rejected.
3. Check that the RAM screen reports values from `/proc/meminfo`, that **Process RAM** shows `dumpsys meminfo` results, and that **Apps used today** shows foreground time if Android has usage data.
4. Open Logs. For each of the four initial permission/app-op commands, check its exact command, stdout/stderr, and `Exit code: 0`. If one fails, the actual error must appear there; enable MIUI **USB debugging (Security settings)**, restart Shizuku, and reconnect.
5. Force-stop Shizuku or reboot the phone. HalkaRAM should show Shizuku not running/binder disconnected without crashing; `/proc/meminfo` remains available in limited mode. Start Shizuku again and reconnect.

No background cleaner or foreground service is included in Step 1. In later steps, both scheduled cleanup and **Clean now** are planned to target only apps explicitly marked **Aggressive**. Apps on the protected list (including WhatsApp by default) must never be intentional targets. Android itself can still reclaim processes under memory pressure, so third-party software cannot promise absolute app survival.
