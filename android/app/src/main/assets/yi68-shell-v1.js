(() => {
  "use strict";
  if (window.top !== window || window.__yi68UiV1) return;
  let changed = false, path = location.pathname;
  const reset = () => {
    if (location.pathname !== path) { changed = false; path = location.pathname; }
  };
  addEventListener("yi68-route", reset);
  addEventListener("popstate", reset);
  addEventListener("input", event => {
    const node = event.target;
    if (node instanceof Element && node.matches("input:not([type=search]),textarea,[contenteditable=true]"))
      changed = true;
  }, true);
  const css = () => {
    if (document.getElementById("yi68-app-shell-v1") || !document.head) return;
    const style = document.createElement("style");
    style.id = "yi68-app-shell-v1";
    style.textContent = ".site-header > .main-nav { display:none!important }" +
      ".site-header > .header-inner:has(.brand-emblem) { display:none!important }" +
      ".site-header:has(> .header-inner .brand-emblem):has(> .main-nav) { min-height:0!important;" +
      " border:0!important; box-shadow:none!important }";
    document.head.appendChild(style);
  };
  css();
  document.addEventListener("DOMContentLoaded", css, { once: true });
  window.__yi68UiV1 = {
    editState() {
      reset();
      if (document.querySelector(".album-student-upload input[type=file]:disabled,.album-export button:disabled ~ [role=status],form[aria-busy=true]"))
        return "busy";
      return changed ? "draft" : "clean";
    },
    closeDialog() {
      const dialogs = document.querySelectorAll("dialog[open]");
      const dialog = dialogs[dialogs.length - 1];
      if (dialog) {
        dialog.dispatchEvent(new Event("cancel", { cancelable: true }));
        if (dialog.open) dialog.close();
        return true;
      }
      const open = document.querySelector('[role="dialog"][data-state="open"]');
      if (!open) return false;
      (open.querySelector(":focus") || open).dispatchEvent(new KeyboardEvent("keydown",
        { key: "Escape", code: "Escape", bubbles: true, cancelable: true }));
      return true;
    },
    privacy() {
      const control = document.querySelector(".site-footer .ops-privacy");
      if (!control) return false;
      control.scrollIntoView({ block: "center" });
      control.focus({ preventScroll: true });
      return true;
    }
  };
})();
