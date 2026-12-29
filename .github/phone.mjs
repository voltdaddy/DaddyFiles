// Tries the app on a phone or an emulator that is connected: every page, then a real transfer both of whose ends are compared.
// node .github/phone.mjs APP.apk path/to/dfiles
import { execFileSync, spawn } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { mkdirSync, rmSync, writeFileSync } from "node:fs";
import { setTimeout as wait } from "node:timers/promises";

const [apk, dfiles] = process.argv.slice(2);
const app = "org.daddyfiles.app", out = "phone-test";
rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });
const adb = (...a) => execFileSync("adb", a, { maxBuffer: 256 << 20, stdio: ["ignore", "pipe", "pipe"] });
const shell = (...a) => adb("shell", ...a).toString().trim();
const hash = (b) => createHash("sha256").update(b).digest("hex");

function screen() {
  try {
    return adb("exec-out", "uiautomator", "dump", "/dev/tty").toString();
  } catch {
    return "";
  }
}
const node = (xml, what) => [...xml.matchAll(/<node [^>]*>/g)].map((m) => m[0]).find((n) => n.includes(`text="${what}"`) || n.includes(`content-desc="${what}"`));

/** Touches what has this text, as soon as it is there. */
async function touch(what, seconds = 40) {
  for (const end = Date.now() + seconds * 1000; Date.now() < end; await wait(500)) {
    const n = node(screen(), what);
    if (!n) continue;
    const [x1, y1, x2, y2] = n.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/).slice(1).map(Number);
    shell("input", "tap", String((x1 + x2) >> 1), String((y1 + y2) >> 1));
    await wait(700);
    return;
  }
  throw new Error(`“${what}” is not on the screen`);
}

function alive() {
  const fault = adb("logcat", "-d", "-b", "crash").toString();
  if (fault.includes(app)) throw new Error("the app ended by itself:\n" + fault.slice(0, 4000));
  shell("pidof", app);
}

try {
  console.log("Android", shell("getprop", "ro.build.version.release"), "on", shell("getprop", "ro.product.cpu.abi"));
  try { adb("uninstall", app); } catch { /* it was not there */ }
  adb("install", apk);
  if (Number(shell("getprop", "ro.build.version.sdk")) <= 29) shell("pm", "grant", app, "android.permission.WRITE_EXTERNAL_STORAGE");
  adb("logcat", "-b", "all", "-c");
  shell("am", "start", "-W", "-n", `${app}/.MainActivity`);
  await touch("Not now");
  for (const page of ["Received", "History", "Settings", "Transfer"]) {
    await touch("Menu");
    await touch(page);
    alive();
    console.log("opened", page);
  }

  const data = randomBytes(40 << 20);
  writeFileSync(`${out}/big.bin`, data);
  adb("forward", "tcp:47999", "tcp:47820");
  const send = spawn(dfiles, ["send", `${out}/big.bin`, "--to", "127.0.0.1:47999", "--yes", "--local", "--port", "47998", "--home", `${out}/home`, "--name", "Check"], { stdio: "ignore" });
  const ended = new Promise((done) => send.on("exit", done));
  await touch("Accept", 60);
  const code = await Promise.race([ended, wait(90_000, "too slow", { ref: false })]);
  if (code !== 0) throw new Error(`sending ended with ${code}`);
  const there = adb("exec-out", "cat", "/sdcard/Download/DaddyFiles/big.bin");
  if (hash(there) !== hash(data)) throw new Error(`the file is not the same: ${there.length} of ${data.length} bytes`);
  shell("rm", "/sdcard/Download/DaddyFiles/big.bin");
  await touch("Done");
  alive();
  console.log("40 MB arrived, identical");
} catch (e) {
  writeFileSync(`${out}/screen.xml`, screen());
  writeFileSync(`${out}/screen.png`, adb("exec-out", "screencap", "-p"));
  writeFileSync(`${out}/log.txt`, adb("logcat", "-d"));
  console.error(String(e));
  process.exitCode = 1;
} finally {
  try { adb("forward", "--remove", "tcp:47999"); } catch { /* it was not there */ }
}
