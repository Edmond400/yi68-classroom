// Uses the pinned website's own ZIP writer and the actual Android adapter JS.
// The message receiver and file picker here are test doubles, not device validation.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { createHash, randomUUID } from "node:crypto";
import { closeSync, existsSync, mkdtempSync, openSync, readFileSync, rmSync, statSync, writeSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { runInNewContext } from "node:vm";
import { writeAlbumZip } from "../../lib/album-export.ts";

const script = readFileSync(new URL("../app/src/main/assets/yi68-save-v1.js", import.meta.url), "utf8");
const root = mkdtempSync(join(tmpdir(), "yi68-stream-"));
const PAGE = "https://thuart68.cn";
const zipOpts = { suggestedName: "合成相册.zip", types: [{ accept: { "application/zip": [".zip"] } }] };
const block = 65536;
const cases = [];

function testBrowser() {
  const source = new Map(), events = new Map();
  const activations = { isActive: false };
  class Element { closest() { return this; } }
  class Anchor extends Element {
    constructor(url, name) { super(); this.href = url; this.download = name; }
    hasAttribute(name) { return name === "download"; }
    click() { throw Error("Website fallback unexpectedly received the link."); }
  }
  let active = null, saved = null, chunks = 0, mode = "normal", alerts = [], largest = 0;
  const reply = (m, status, message = "") => queueMicrotask(() => {
    bridge.onmessage({ data: JSON.stringify({ id: m.id, r: m.r, status, message }) });
  });
  let inFlight = false;
  const bridge = { postMessage(encoded) {
    const m = JSON.parse(encoded);
    switch (m.op) {
      case "begin":
        assert.equal(active, null);
        if (mode === "picker cancelled") return reply(m, "cancel");
        active = { id: m.id, fd: openSync(join(root, m.id), "wx"), path: join(root, m.id), seq: 0,
          name: m.name, size: m.size, bytes: 0 };
        reply(m, "ok");
        break;
      case "chunk": {
        assert.equal(inFlight, false, "second chunk arrived before ACK");
        assert.equal(m.id, active.id);
        assert.equal(m.seq, active.seq++);
        const decoded = Buffer.from(m.data, "base64");
        assert(decoded.length > 0 && decoded.length <= block);
        largest = Math.max(largest, decoded.length);
        chunks++;
        writeSync(active.fd, decoded);
        active.bytes += decoded.length;
        inFlight = true;
        queueMicrotask(() => {
          inFlight = false;
          if (mode === "cancel mid-stream") {
            closeSync(active.fd);
            rmSync(active.path);
            active = null;
            return reply({ ...m, r: -1 }, "cancel");
          }
          reply(m, "ok");
        });
        break;
      }
      case "commit":
        assert.equal(m.seq, active.seq);
        if (active.size >= 0) assert.equal(active.size, active.bytes);
        closeSync(active.fd);
        saved = active;
        active = null;
        reply(m, "ok");
        break;
      case "cancel":
        closeSync(active.fd);
        rmSync(active.path);
        active = null;
        reply(m, "ok");
        break;
      default: assert.fail("Unknown operation");
    }
  }};
  const window = { Yi68SaveV1: bridge };
  window.top = window;
  const document = { addEventListener: (type, cb) => events.set("document:" + type, cb) };
  const globals = {
    window, document, HTMLAnchorElement: Anchor, Element,
    btoa, Uint8Array, setTimeout, clearTimeout, AbortController, DOMException, URL, performance,
    navigator: { userActivation: activations }, crypto: { randomUUID },
    location: { pathname: "/albums/mock", origin: PAGE, href: PAGE + "/albums/mock" },
    addEventListener: (type, cb) => events.set(type, cb),
    alert: value => alerts.push(value),
    fetch: async url => {
      if (!source.has(url)) throw Error("No fixture for " + url);
      return source.get(url)();
    }
  };
  runInNewContext(script, globals, { filename: "yi68-save-v1.js" });
  const realClick = () => events.get("click")({ isTrusted: true, target: new Element() });
  return {
    picker: () => window.showSaveFilePicker(zipOpts),
    realClick,
    setMode: value => { mode = value; },
    saved: () => saved,
    active: () => active,
    chunks: () => chunks,
    largest: () => largest,
    alerts: () => alerts,
    blob: (url, name, response) => {
      source.set(url, response);
      new Anchor(url, name).click();
    },
    anchor: (url, name, response) => {
      source.set(url, response);
      const a = new Anchor(url, name);
      let prevented = false;
      events.get("document:click")({ target: a, isTrusted: true, defaultPrevented: false,
        preventDefault: () => { prevented = true; } });
      assert.equal(prevented, true);
    }
  };
}

function photos(n, bytes) {
  return Array.from({ length: n }, (_, i) => ({
    id: String(i + 1), filename: "同名.jpg", mime: "image/jpeg", size: bytes,
    album_id: "isolated", album_title: "同班", activity_date: "2026-12-01"
  }));
}

function image(photo) {
  let left = photo.size;
  const pattern = Number(photo.id) % 251;
  return Promise.resolve(new Response(new ReadableStream({
    pull(controller) {
      if (left === 0) return controller.close();
      const size = Math.min(left, 111111);
      controller.enqueue(new Uint8Array(size).fill(pattern));
      left -= size;
    }
  })));
}

async function zip(n, bytes) {
  const b = testBrowser();
  await assert.rejects(b.picker(), { name: "AbortError" });
  b.realClick();
  const dest = await (await b.picker()).createWritable();
  const set = photos(n, bytes);
  await writeAlbumZip(set, image, value => dest.write(value));
  assert.equal(b.saved(), null, "not reported as saved before close");
  await dest.close();
  assert(b.largest() <= block && b.chunks() >= Math.ceil((n * bytes) / block));
  const path = b.saved().path;
  execFileSync("unzip", ["-tqq", path]);
  const entries = execFileSync("unzip", ["-Z", "-1", path], { encoding: "utf8" }).trim().split("\n");
  assert.equal(entries.length, n);
  assert.equal(new Set(entries).size, n);
  for (const [i, entry] of entries.entries()) {
    const data = execFileSync("unzip", ["-p", path, entry], { maxBuffer: bytes + 1024 });
    assert.equal(data.length, bytes);
    assert.equal(createHash("sha256").update(data).digest("hex"),
      createHash("sha256").update(Buffer.alloc(bytes, (i + 1) % 251)).digest("hex"));
  }
  cases.push(n + " photos / " + statSync(path).size + " ZIP bytes / " + b.chunks() + " ACKs");
}

async function eventually(check) {
  const stop = performance.now() + 2000;
  while (!check()) {
    if (performance.now() > stop) assert.fail("Timed out waiting for final save state");
    await delay(10);
  }
}

try {
  await zip(1, 12);
  await zip(4, 220721);
  await zip(31, 3590000);
  const b = testBrowser();
  b.realClick();
  b.setMode("picker cancelled");
  await assert.rejects((await b.picker()).createWritable(), { name: "AbortError" });
  assert.equal(b.saved(), null);
  b.setMode("cancel mid-stream");
  const aborted = await (await b.picker()).createWritable();
  await assert.rejects(aborted.write(new Uint8Array(block)), { name: "AbortError" });
  assert.equal(b.active(), null);
  assert.equal(b.saved(), null);
  b.setMode("normal");
  const interrupted = await (await b.picker()).createWritable();
  await assert.rejects(writeAlbumZip(photos(3, block), async photo => {
    if (photo.id === "2") throw Error("synthetic network interrupted");
    return image(photo);
  }, value => interrupted.write(value)), /synthetic network/);
  const partial = b.active().path;
  await interrupted.abort();
  assert.equal(existsSync(partial), false);
  b.anchor(PAGE + "/api/albums/photos/test?download=1", "原图.jpg", () => new Response(
    Uint8Array.of(255, 216, 255, 9), { headers: { "Content-Type": "image/jpeg", "Content-Length": "4" } }));
  await eventually(() => b.saved()?.name === "原图.jpg");
  assert.deepEqual(readFileSync(b.saved().path), Buffer.from([255, 216, 255, 9]));
  b.anchor(PAGE + "/api/albums/photos/repeated-length", "重复长度.jpg", () => new Response(
    Uint8Array.of(255, 216, 255, 9), { headers: { "Content-Type": "image/jpeg", "Content-Length": "4, 4" } }));
  await eventually(() => b.saved()?.name === "重复长度.jpg");
  assert.equal(b.saved().size, 4);
  assert.deepEqual(readFileSync(b.saved().path), Buffer.from([255, 216, 255, 9]));
  b.anchor(PAGE + "/api/albums/photos/unknown-length", "未知长度.jpg", () => new Response(
    Uint8Array.of(255, 216, 255, 9), { headers: { "Content-Type": "image/jpeg", "Content-Length": "unknown" } }));
  await eventually(() => b.saved()?.name === "未知长度.jpg");
  assert.equal(b.saved().size, -1);
  assert.deepEqual(readFileSync(b.saved().path), Buffer.from([255, 216, 255, 9]));
  b.anchor(PAGE + "/api/albums/photos/conflicting-length", "冲突长度.jpg", () => new Response(
    Uint8Array.of(255, 216, 255, 9), { headers: { "Content-Type": "image/jpeg", "Content-Length": "4, 5" } }));
  await eventually(() => b.alerts().length === 1);
  assert(b.alerts()[0].includes("长度信息不一致"));
  b.anchor(PAGE + "/api/albums/photos/oversize", "过大.jpg", () => new Response(
    Uint8Array.of(255, 216, 255, 9), { headers: { "Content-Type": "image/jpeg", "Content-Length": "8589934593" } }));
  await eventually(() => b.alerts().length === 2);
  assert(b.alerts()[1].includes("超出保存范围"));
  assert.equal(b.saved()?.name, "未知长度.jpg");
  b.blob("blob:" + PAGE + "/fixture", "管理员导出.csv", () => new Response("id,total\n1,8\n", {
    headers: { "Content-Type": "text/csv" }
  }));
  await eventually(() => b.saved()?.name === "管理员导出.csv");
  assert.equal(readFileSync(b.saved().path, "utf8"), "id,total\n1,8\n");
  b.anchor(PAGE + "/login", "假文件.jpg", () => new Response("<html>Login</html>", {
    headers: { "Content-Type": "text/html" }
  }));
  await eventually(() => b.alerts().length === 3);
  assert(b.alerts()[2].includes("未保存"));
  assert.equal(b.saved()?.name, "管理员导出.csv");
  console.log("PASS: " + cases.join(" | "));
  console.log("PASS: user activation, picker cancellation, mid-stream cancellation, partial removal, retry, duplicate entry names, same-origin image, duplicate/unknown/conflicting/oversized lengths, authenticated Blob shape, HTML rejection");
} finally {
  rmSync(root, { recursive: true, force: true });
}
