# DaddyFiles

Sends files between phones and PCs, straight from one device to the other. Open source, no ads, no account, no server.

- **Lossless.** Every piece is checked with BLAKE3. A file gets its real name only when all of it is right.
- **Goes on after an error.** Lost connection, closed app or restart: it continues from what was already checked.
- **Several devices at once.** Each one runs on its own. A slow or failed one does not hold up the others.
- **Private.** TLS 1.3 with a key for each device. The first time, both screens show the same six digits.

How it works and why is in [docs/DESIGN.md](docs/DESIGN.md). What is new is in [CHANGELOG.md](CHANGELOG.md).

## Download

From the [newest release](https://github.com/voltdaddy/DaddyFiles/releases/latest):

- **Phone** (Android 10 or newer): `DaddyFiles-….apk`. Android asks once whether your browser may install apps, and Google Play Protect may offer to
  scan it, because it does not come from the Play Store: Scan app, then Install.
- **PC** (Windows 10 or 11): `DaddyFiles.exe`. It needs no installing; put it into a folder of your own.
  It has no paid certificate, so Windows may warn that it does not know the program: More info, Run anyway.

Newer versions come from inside the app: **Settings, Check for updates**. It asks GitHub only when you press it, and installs only what is
signed with the key of DaddyFiles. Something went wrong? **Report a problem** beside it shows a short text that you can send, or open an
[issue](https://github.com/voltdaddy/DaddyFiles/issues). Nothing is ever sent by itself.

## State

| Part | State |
| --- | --- |
| `core/` (Rust) | Works and is tested |
| `cli/`, the `dfiles` tool (Rust) | Works |
| `android/` (Kotlin, over `bridge/` in Rust) | Works on an S25 with Android 16 and in the emulator |
| `desktop/` (Tauri and SolidJS, with the core inside) | Works |
| Direct Wi-Fi link between a phone and a PC (`wlan/`) | Works |
| Direct Wi-Fi link between two phones | Works between two emulators, not yet tried with two real phones |
| Direct link between two PCs | No. They need the same network |

Every change is checked by GitHub: the tests of the core and of both apps, a real transfer to Android 10, 13 and 15 in emulators, and known holes in
the libraries. Real phones differ more than emulators do, so reports from other phones than an S25 are very welcome.

## Connecting

Nobody has to think about networks. One presses **Receive**, the other presses **Send** and touches the device on the radar.
The devices find each other over Bluetooth and make a direct Wi-Fi link by themselves, with or without a router.
A device that was used before needs only DaddyFiles to be open. The first page asks once for what this needs.

Between two phones there is also **Scanner**, beside USB: the receiving phone shows a code, the sending one points its camera at it, and the files go there at
once. No device has to be chosen and no numbers have to be compared. It also works between phones that do not find each other over Bluetooth.

### Choosing the way

Above the button for sending stands how the files go. **Auto** always takes the fastest way. **Direct** goes from one device to the other without a router, and
**Router** over the Wi-Fi that both are in. On the direct link a PC has no internet until the files are done, unless it has a network cable; phones keep theirs.
The app says so before. Two PCs need the same network.

### Through a USB cable

Press **USB** at the top of the page for sending or receiving. The phone needs USB tethering switched on, which Android lets only you do;
the page opens the right settings. Windows already has what it needs. How fast it is depends on the cable: about 40 MB/s with a USB 2 cable,
which is slower than a direct Wi-Fi link. A USB 3 cable has not been tried yet. While tethering is on, the PC uses the internet of the phone.

## On the phone

- **Tap** shows a preview over the list: pictures, videos and music play right there. **Hold** starts selecting, then a tap selects.
  Hold and pull to select everything on the way. While selecting, holding a picture or video shows it.
- In the preview two fingers enlarge a picture or a video, one finger moves it then, and touching a picture twice goes there and back.
- **Search** in Files looks through every folder of the phone at once: words in any order, also from the names of the folders, and small typing mistakes are forgiven.
- While scrolling an arrow back to the top appears, and the thin bar at the right side can be pulled.
- Sorted by date, each day has a box at its right end that selects the whole day.
- **Received** in the menu lists what arrived. A tap opens it with the app that Android suggests, holding shows more: open with, open in folder, share, send again, details, delete.
- **Send to** shows the devices around you on a radar, each with its own animal. With Bluetooth allowed, near ones are near and far ones far.
- **System apps** are a list of their own, read only when it is opened.

The popup's letters are [Figtree](https://github.com/erikdkennedy/figtree), under the SIL Open Font License.

## On the PC

- The same radar with the same animals.
- Chosen files are shown as pictures, in a grid, a list or a compact list, with a bar to search, sort and clear them. A click shows one closely; videos and music play there.

## Building

Needs Rust. For the phone also its Android targets, `cargo-ndk`, a JDK, the Android SDK and NDK 30. For the PC also Node.js.

```
cargo test
cargo build --release -p dfiles

cd desktop
npm install
npx tauri build --no-bundle              # target/release/DaddyFiles.exe
npx tauri build                          # the same with an installer

cd android
gradlew assembleRelease                  # all phones
gradlew assembleRelease -Pabi=x86_64     # only the emulator, quicker
```

## Making a release

Raise the version in `Cargo.toml` (everything else takes it from there), say what is new in `CHANGELOG.md`, commit and push. Then:

```
.\release.ps1            # tests, builds and signs everything into dist/
.\release.ps1 -Publish   # the same, and puts it on GitHub, where every app finds it
```

It needs the folder `keys/`, which is not in git. Whoever builds without it gets an app with a debug key, which takes no updates.

## Trying it without a phone

Start receivers on the PC, each in its own window. `--local` keeps them out of reach of the network.

```
dfiles receive --local --yes --name "Desktop PC" --port 47820 --home try/pc1 --to "try/Desktop PC"
dfiles receive --local --yes --name "Laptop" --port 47830 --home try/pc2 --to "try/Laptop"
```

In the emulator the PC has the address `10.0.2.2`, so type `10.0.2.2:47820` and `10.0.2.2:47830` under "Not in the list?".
To send to the emulator:

```
adb forward tcp:47899 tcp:47820
dfiles send FILE --local --to 127.0.0.1:47899 --port 47840 --home try/pc3
```

## Licence

GPL-3.0 or later, see [LICENSE](LICENSE). A VoltDaddy production.
