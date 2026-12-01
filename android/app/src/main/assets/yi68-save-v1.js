(() => {
  "use strict";
  const bridge = window.Yi68SaveV1;
  if (window.top !== window || !bridge || window.__yi68SaveInstalledV1) return;
  Object.defineProperty(window, "__yi68SaveInstalledV1", { value: true });
  const block = 65536, limit = 8 * 1024 * 1024 * 1024;
  let req = 0, task = null, lastActivation = -Infinity;
  const pending = new Map();
  const cancelled = () => new DOMException("已取消保存。", "AbortError");
  const recentActivation = () => navigator.userActivation?.isActive || performance.now() - lastActivation < 90000;
  function rpc(id, op, payload) {
    return new Promise((resolve, reject) => {
      const r = ++req;
      const timer = op === "begin" ? 0 : setTimeout(() => {
        pending.delete(r);
        reject(new Error("等待系统文件写入超时。"));
      }, 45000);
      pending.set(r, { id, resolve, reject, timer });
      try { bridge.postMessage(JSON.stringify({ id, op, r, ...payload })); }
      catch (_) {
        pending.delete(r);
        clearTimeout(timer);
        reject(new Error("无法连接 Android 保存服务。"));
      }
    });
  }
  bridge.onmessage = event => {
    let message;
    try { message = JSON.parse(event.data); } catch (_) { return; }
    if (!task || message.id !== task.id) return;
    if (message.r === -1 && message.status === "cancel") {
      task.controller.abort();
      for (const [number, item] of pending) {
        if (item.id !== task.id) continue;
        clearTimeout(item.timer);
        pending.delete(number);
        item.reject(cancelled());
      }
      if (task) task = null;
      return;
    }
    const item = pending.get(message.r);
    if (!item || item.id !== message.id) return;
    pending.delete(message.r);
    clearTimeout(item.timer);
    if (message.status === "ok") item.resolve();
    else if (message.status === "cancel") item.reject(cancelled());
    else item.reject(new Error(message.message || "文件未保存。"));
  };
  function encode(bytes) {
    let chars = "";
    for (let i = 0; i < bytes.length; i += 8192)
      chars += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192));
    return btoa(chars);
  }
  async function sink(name, mime, size, controller = new AbortController()) {
    if (task) throw new Error("请先完成或取消当前保存。");
    if (!Number.isSafeInteger(size) || size < -1 || size > limit) throw new Error("文件大小超出保存范围。");
    const current = { id: crypto.randomUUID(), controller };
    task = current;
    let seq = 0, count = 0, closed = false;
    const buffer = new Uint8Array(block);
    const check = () => { if (closed || controller.signal.aborted || task !== current) throw cancelled(); };
    try { await rpc(current.id, "begin", { name, mime, size }); check(); }
    catch (error) {
      if (task === current) task = null;
      throw error;
    }
    async function flush() {
      check();
      if (!count) return;
      await rpc(current.id, "chunk", { seq, data: encode(buffer.subarray(0, count)) });
      seq += 1;
      count = 0;
    }
    async function abort() {
      if (closed) return;
      closed = true;
      controller.abort();
      if (task !== current) return;
      try { await rpc(current.id, "cancel", {}); }
      catch (_) { /* The page may already be closing. */ }
      finally { if (task === current) task = null; }
    }
    return {
      async write(bytes) {
        check();
        if (!(bytes instanceof Uint8Array)) throw new TypeError("Expected a byte chunk");
        for (let i = 0; i < bytes.length;) {
          const take = Math.min(block - count, bytes.length - i);
          buffer.set(bytes.subarray(i, i + take), count);
          count += take;
          i += take;
          if (count === block) await flush();
        }
      },
      async close() {
        try {
          await flush();
          await rpc(current.id, "commit", { seq });
          closed = true;
          if (task === current) task = null;
        } catch (error) { await abort(); throw error; }
      },
      abort
    };
  }
  const browserPicker = window.showSaveFilePicker;
  // The inspected site's exporter calls this during the click and awaits createWritable just once.
  // No archive bytes are buffered by its Blob fallback on this path.
  try {
    Object.defineProperty(window, "showSaveFilePicker", {
      configurable: true, writable: true,
      value: async function (options) {
        const name = options?.suggestedName;
        const albumPage = /^\/(?:albums(?:\/|$)|admin(?:\/|$))/.test(location.pathname);
        if (albumPage && typeof name === "string" && name.toLowerCase().endsWith(".zip") &&
            options?.types?.some(type => type.accept && Object.prototype.hasOwnProperty.call(type.accept, "application/zip"))) {
          if (!recentActivation()) throw cancelled();
          return { createWritable: () => sink(name, "application/zip", -1) };
        }
        if (typeof browserPicker === "function") return browserPicker.call(window, options);
        throw new DOMException("没有可用的浏览器写入位置。", "NotSupportedError");
      }
    });
  } catch (_) { /* Older WebView: the Blob download hook still works when backed by disk. */ }

  function disposition(value) {
    const utf = /(?:^|;)\s*filename\*\s*=\s*UTF-8'[^']*'([^;]+)/i.exec(value || "");
    if (utf) try { return decodeURIComponent(utf[1].trim()); } catch (_) { /* fallback */ }
    const plain = /(?:^|;)\s*filename\s*=\s*(?:"([^"]*)"|([^;]+))/i.exec(value || "");
    return plain && (plain[1] || plain[2]);
  }
  function downloadLength(headers) {
    const encoding = (headers.get("Content-Encoding") || "").trim().toLowerCase();
    const raw = headers.get("Content-Length");
    if (!raw || (encoding && encoding !== "identity")) return -1;
    const values = raw.split(",").map(value => value.trim());
    // Some WebView responses expose the same length more than once. If no
    // reliable integer is available, the native streaming limit still applies.
    if (!values.every(value => /^\d+$/.test(value))) return -1;
    const lengths = values.map(Number);
    if (lengths.some(value => !Number.isSafeInteger(value) || value > limit))
      throw new Error("文件大小超出保存范围。");
    if (!lengths.every(value => value === lengths[0]))
      throw new Error("服务器返回的文件长度信息不一致，请重新下载。");
    return lengths[0];
  }
  async function saveAnchor(a, url) {
    if (task) { alert("请先完成或取消当前保存。"); return; }
    const controller = new AbortController();
    let file, reader;
    try {
      // Start reading while the Blob URL is still live; some site buttons revoke it shortly after clicking.
      const response = await fetch(url.href, {
        credentials: "same-origin", mode: "same-origin", redirect: "error",
        cache: "no-store", signal: controller.signal
      });
      if (!response.ok || !response.body) throw new Error("文件连接未完成。请检查网络或登录状态后重试。");
      const mime = (response.headers.get("Content-Type") || "application/octet-stream").split(";")[0].trim().toLowerCase();
      if (mime === "text/html" || mime === "application/xhtml+xml") throw new Error("服务器返回了网页，文件未保存。");
      const size = downloadLength(response.headers);
      const pathName = url.protocol === "https:" && url.pathname.split("/").pop();
      const name = a.download || disposition(response.headers.get("Content-Disposition")) ||
          (pathName && pathName.includes(".") ? pathName : "艺68文件");
      file = await sink(name.slice(0, 500), mime, size, controller);
      reader = response.body.getReader();
      for (;;) {
        const part = await reader.read();
        if (part.done) break;
        await file.write(part.value);
      }
      await file.close();
    } catch (error) {
      await file?.abort();
      controller.abort();
      if (error.name !== "AbortError") alert(error.message || "文件未保存。");
    } finally { reader?.releaseLock(); }
  }
  function allowed(a, blobOnly) {
    if (!a || !a.hasAttribute("download") || !recentActivation()) return null;
    try {
      const u = new URL(a.href, location.href);
      if (u.origin !== location.origin || u.username || u.password) return null;
      if (u.protocol === "blob:") return u;
      return !blobOnly && u.protocol === "https:" ? u : null;
    } catch (_) { return null; }
  }
  const anchorClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    const url = allowed(this, true);
    if (url) { void saveAnchor(this, url); return; }
    return anchorClick.call(this);
  };
  addEventListener("click", event => {
    if (event.isTrusted && event.target instanceof Element &&
        event.target.closest("a,button,input,[role=button],label"))
      lastActivation = performance.now();
  }, true);
  document.addEventListener("click", event => {
    if (!event.isTrusted || event.defaultPrevented ||
        !(event.target instanceof Element)) return;
    const a = event.target.closest("a[download]");
    const url = allowed(a, false);
    if (!url) return;
    event.preventDefault();
    void saveAnchor(a, url);
  });
  addEventListener("pagehide", () => {
    if (!task) return;
    const old = task;
    old.controller.abort();
    void rpc(old.id, "cancel", {}).catch(() => {});
  });
})();
