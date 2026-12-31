# DaddyFiles: engineering design

28 December 2026

## What and why

An open source app that moves files between phones and PCs on the same network or over a direct Wi-Fi link.
No ads, no account, no server.

1. **Lossless.** Every received byte is checked. A file appears under its real name only when all of it has been checked.
2. **Goes on after an error.** A cut connection, a closed app or a restart loses nothing that was already checked.
3. **Several devices at once.** One send can go to many devices. One slow or failed device does not affect the others.
4. **Fast.** The Wi-Fi link should be the limit, not the app.

Not part of version 1: iPhone, Mac, sending over the internet.

## Parts

| Folder | What it is |
| --- | --- |
| `core/` | Rust. Identity, encryption, protocol, sending, receiving, resuming, finding devices. Knows nothing about screens |
| `cli/` | Rust. A command-line tool over the core, for tests and speed measurements |
| `api/` | Rust. The core as questions and answers in JSON, for any screen |
| `bridge/` | Rust. The door to `api` for Kotlin (JNI) |
| `android/` | Kotlin and Jetpack Compose. Screens, permissions, Wi-Fi, background service |
| `desktop/` | The Windows app: SolidJS screens in a Tauri window, with `api` in the same program |

The desktop screens were first made with Compose, to share Kotlin with the phone. Text and movement were not smooth enough,
and it carried a Java runtime of 100 MB. In the WebView2 that Windows already has, the app is 11 MB and draws every frame of the screen.

- Rust tells the screen what changed, about eight times a second, and only when something changed.
- The steps in between are filled at the rate of the screen (`motion.tsx`). They touch only transforms and one canvas, never the text.

## Transfer

One encrypted **control** connection and several encrypted **data** connections, all TCP with TLS 1.3.
TCP, because phones and PCs do most of its work in the kernel; QUIC costs far more processor time at these speeds.

- Files are cut into 1 MiB chunks. A small file is one chunk, and many small files travel in one write, so they do not wait for each other.
- Each chunk carries its BLAKE3 hash. The receiver checks it before the chunk counts. A bad chunk is asked for again.
- Data goes to a hidden part file. The hash of each good chunk goes to a journal after the data has been written.
- When all chunks of a file are good, the file is flushed to disk and renamed. An existing file is never overwritten.
- The sender shows only what the receiver has confirmed.

### After an error

- Both sides ping each other. A silent connection is dead after 10 seconds.
- The sender reconnects by itself, with the same transfer id. The receiver says what it has and gets the rest.
- What the journal says is not trusted after a restart: the chunks are read from disk and hashed again.
- If a source file has changed since, that file starts again. Two versions are never mixed.
- If only the last "complete" message was lost, a receipt on the receiver prevents sending everything twice.
- After two minutes without contact the transfer waits for the user, also across restarts.

### Several devices

Each target has its own connections, thread set and state, over one shared list of files. Wi-Fi time is shared, so
three phones on one link each get about a third of its speed.

### Direct link

The devices make the way to each other by themselves. The user only chooses whom to send to.

- **Finding.** Every open app calls out over Bluetooth: the first half of its id, whether it is a phone, and its name. No network is needed for that.
- **Who makes the network.** Between two phones the one that receives, because Wi-Fi Direct is much faster towards the phone that made it.
  With a PC always the phone, and when it sends, as a hotspot of the app: that sends three times as fast from an S25 as Wi-Fi Direct (70 against 20 MB/s). When one phone sends to several, the sender.
- **The way in** is also called out over Bluetooth: the end of the network's name, its password and channel, and whom it is meant for.
  Android lets an app into a Wi-Fi Direct network whose name and password it knows without asking anybody.
- **The channel** is the one of the router that the phone is connected to. Left to itself Android takes any, and a phone on two channels at once
  jumps between them: 31 to 37 MB/s instead of 81 to 87 (S25, 1 January 2027). Where that channel is not allowed, any other of 5 GHz.
- **By choice** (`Method.kt`, `method.ts`): Auto, Direct or Router. With Router the sender says `Stay` behind its offer, and then nobody makes or takes
  another way for these files; older versions pass over that word. Wi-Fi Direct and the hotspot are not offered separately, because a wrong choice between
  them costs three quarters of the speed. Bluetooth carries no files: it manages about 0.2 MB/s. Times are only shown once that way has been measured here.
- **On the same Wi-Fi** the files start at once. When more than 12 seconds are left, one side makes a network, tells the other over the
  encrypted line, and the running files change over. Of two addresses of a device the one in the direct network always wins (`discover.rs`).
- **Afterwards** every link ends by itself, and a PC goes back to its own Wi-Fi.
- A PC changes its network by itself only for a phone whose number was compared before. For others it asks.

What this gives away: anybody near can read the password and enter that network while it lasts. It is a new one each time the app starts,
there is no internet in it, and everything sent is encrypted for the other device. A stranger still has to compare the six digits.
Somebody could imitate the Bluetooth call of a known phone and draw a PC into another network for up to twenty seconds. He gets no files and
cannot send any, because the devices prove their keys to each other.

- A running transfer changes over by the same means as after an error: it connects again and goes on.
- A busy radio does not find a new network, so the files rest for the moment of the change.
- While the PC is in the link, Windows must not look for other networks. That alone more than doubled the speed.

### The wave

One transfer alone over Wi-Fi shows two hands and a wave of plasma to the other device (`Wave.kt`; `wave-clock.ts`, `wave.ts`), several at once show none.
A clockwork without anything to draw with says where everything is, is the same in both apps and has tests. The width of the wave, the speed of its current
and the trembling of the hands follow the speed of the files. While paused nothing flies, and a ball with lightning stays between the palms.

- **The plasma** is one text for both, `art/plasma.glsl`: GLSL in WebGL on the PC, AGSL in a `RuntimeShader` on the phone. It is drawn with 1.6 dots for each dp
  and made larger, because it is soft anyway: a quarter of the work on a phone.
- **The files come first.** Before Android 13, without WebGL, and where 45 pictures come late, the same shapes are drawn plainly instead.
- The hands (`art/hands.webp`, and `hands-lit.webp` in the light of what they hold) were made with an image generator for this app.

### Scanner

The code on the screen of a receiving phone (`Invite` in `Scan.kt`) is an ordinary Wi-Fi code with one more field, `DF:<id>,<channel>,<name>`, which other
cameras pass over. So it says how to get in and also who is there. The sender goes into the network and accepts no other device than the one with that id,
which nobody can imitate without its key. That is why no numbers are compared (`Target.scanned`); the receiver still has to accept. When the phone can make no
network, the code has only the id and the address on the same Wi-Fi.

The pictures of the camera go to `rqrr` in Rust, straight from the memory of the camera, and are not kept.

### Search

`search.rs` reads the names of everything below a folder with eight threads and keeps them in memory, once more each time a search begins. An answer then
needs the disk only for the size and date of what is shown. Every word must be in the name or in the names of the folders around it, at least one in the name
itself. The order: the name itself, its beginning, the beginning of a word in it, anywhere; the newer first. Only when nothing fits, one or two wrong letters are allowed.

### USB cable

With USB tethering on, the phone is a network card for the PC, so finding, encryption, checking and going on after a break are the same as over Wi-Fi.
The other ways were worse: accessory mode may need a driver on Windows, MTP cannot go on in the middle of a file, and ADB is for developers.

- **Which network is a cable** says the name of the network card on Android (`rndis0`, `ncm0`, `usb0`) and the driver on Windows ("Remote NDIS", "NCM"). See `cable.rs`.
- **Only by choice.** Whoever is heard over a cable is kept in a list of its own and never appears on the radar. A transfer that was started over the
  cable (`Target.cable`) does not change over to Wi-Fi.
- **Cable out:** the links in that network are closed within two seconds, and the transfer stops with "The USB cable was taken out". Continue takes the cable
  if it is there again, else any other way.
- The address in a cable's network is another one each time, so it is not remembered for known devices.
- Android has no way for an app to switch tethering on. The page opens the settings and notices by itself when it is on (`USB_STATE`).
- **The beam** (`Beam.kt`, `beam.ts`) runs from the side the files come from, and its strength follows the speed. The hand and the spiral are drawn once and then
  only moved, at most sixty times a second: drawing them anew each time cost half of the speed where the processor draws.
- Windows prefers the phone's internet while tethering is on. An app without administrator rights cannot change that, so both apps say it.

Through a router every byte crosses the air twice, on the same channel. With the phone in the next room that gave 14 MB/s where
the disk could read 118. So when files crawl for three seconds with more than ten to go, both screens say that there is a faster way
and what to press. A link made that way ends by itself when the files are over, and the PC goes back to its own Wi-Fi.

Measured on 28 December 2026, S25 and Intel AX200, 80 MHz: 65 to 90 MB/s from PC to phone with Wi-Fi Direct,
70 to 80 MB/s from phone to PC with the phone's hotspot. The other combinations are much slower, so the app chooses by direction.

## Versions and updates

- **Old and new together.** `VERSION` in `wire.rs` is the language, not the number of the app. Both sides use the lower of the two, new kinds of messages are
  only added at the end, and unknown ones are passed over. Only a device older than `OLDEST` is told to update.
- **Updates** come from the releases on GitHub, only when the user presses the button. `update.json` names the files with their size and SHA-256, and `update.sig`
  is an Ed25519 signature of it. The public half of the key is in `api/src/update.pub`. So a stolen GitHub account is not enough to bring another
  program to anybody. A lower version is never taken.
- **On Android** the system installs it, asks the first time, and refuses an app with another signing key. **On Windows** the program renames itself, puts the
  new one in its place and starts it; if anything fails, the old one is back.
- **Reports** hold the version, the model and the last fault, without names of files. The user reads them and sends them himself.

## Phone screens

- The pages of all six categories are made while nobody touches anything, and stay. Changing over only moves two finished pages:
  making one took 20 to 36 ms on the S25, which is three or four frames in which nothing moved.
- A circle shows only for what takes longer than 150 ms.
- Lists make only the rows that are on the screen. Sorting and grouping happen away from the drawing thread.
- The radar moves in the drawing layer only: nothing is measured or composed again while it runs.
- Near and far come from the strength of a small Bluetooth call that each open app sends. It holds a piece of the device id and nothing else.
  Without Bluetooth everything works, with all devices at the same distance.
- A device's animal comes from its id. If another device has that animal already, the next free one is taken and remembered.
- A name takes at most two lines of 17 letters.

Measured on 28 December 2026 on the S25 at 120 Hz: radar 121 frames a second with none late, scrolling 1.4 % late,
opening and closing a picture 2 % late.

## The PC window and the files on the PC

- Small pictures come from the Windows shell (`thumb.rs`), which already has most of them and knows photos, videos and documents.
- The window may read only what the user chose in this session. Nothing else on the PC can be reached from it.
- For the radar the PC listens to Bluetooth only while its window is open and nothing is being sent: Bluetooth and Wi-Fi share one antenna.

## What arrived

- A received file keeps the date it had on the other device. "Received today" therefore comes from the time at which it got its name on this phone.
- Another app gets access to the one file that is opened or shared, not to the folder.

## Security

- Each device has its own key and self-signed certificate. Its id is the hash of that certificate.
- Both sides prove their key (mutual TLS 1.3).
- At the first contact both screens show the same six digits. They come from a commit-then-reveal exchange, so someone
  in the middle has one guess in a million. Both people confirm.
- Names from the other side are cleaned: no absolute paths, no `..`, no reserved names.

## Rules

- No unchecked data under a real file name. No success message before the receiver has confirmed everything.
- Errors reach the user in words. A fault in one transfer does not touch another.
- Every fault gets a test that fails first.
