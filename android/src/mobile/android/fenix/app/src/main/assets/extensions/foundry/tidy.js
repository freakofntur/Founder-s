/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

/**
 * Foundry: keeps pages readable in Group view windows (owner, 2026-12-06: "my preview is often ruined by pop ups about
 * cookies and going on app instead of website").
 *
 * - Hides cookie-consent banners and "open in the app" banners and sheets, and lets the page scroll again if a banner
 *   had locked it.
 * - YouTube: in a small window (a Group view window, not a full-screen Page), hides its cramped top bar and filter
 *   chips; in search results, hides Shorts.
 */
(function () {
  if (window.top !== window || !/^https?:$/.test(location.protocol) || window.foundryTidyRunning) {
    return;
  }
  window.foundryTidyRunning = true;

  /** Cookie-consent tools and app banners, by the names they always use. */
  const KNOWN = [
    "#onetrust-consent-sdk",
    "#onetrust-banner-sdk",
    "#CybotCookiebotDialog",
    "#CybotCookiebotDialogBodyUnderlay",
    ".fc-consent-root",
    "#qc-cmp2-container",
    "#didomi-host",
    "#usercentrics-root",
    "#cmpbox",
    "#cmpwrapper",
    ".cc-window",
    "#cookie-law-info-bar",
    ".cky-consent-container",
    "#truste-consent-track",
    ".trustarc-banner",
    '[id^="sp_message_container"]',
    ".osano-cm-window",
    "#iubenda-cs-banner",
    "#cookie-notice",
    "#gdpr-cookie-message",
    "#BorlabsCookieBox",
    "#hs-eu-cookie-confirmation",
    "#smartbanner",
    ".smartbanner",
    "#branch-banner-iframe",
    ".branch-banner",
    "ytm-mealbar-promo-renderer",
    "ytm-upsell-dialog-renderer",
    "xpromo-new-app-selector",
    "shreddit-async-loader[bundlename='xpromo_nsfw_blocking_modal']",
  ];

  /** Words that give away a pop-up that isn't the page: cookie consent, or a push to the app. */
  const POPUP_TEXT =
    /\b(cookies?|consent|open (in )?(the )?app|get the (full )?(app|experience)|use the app|continue in (the )?app|download (the|our) app|(see|watch|view) (more|this \w+) in the app)\b/i;

  /**
   * Whether this page is shown in a Group view window (a preview), not full screen: the window is clearly smaller
   * than the phone's screen. In a preview every pop-up goes, whatever it says (owner, 2026-12-06: Instagram's "See
   * this post in the app", cookie walls); a full page keeps them, so they can still be answered there.
   */
  function inPreview() {
    return window.innerWidth < screen.width * 0.85 || window.innerHeight < screen.height * 0.6;
  }

  /**
   * Google's and YouTube's own pages are never cleared this way: Google's AI answer lives in a floating, full-window
   * container that starts out empty, and hiding it as a "pop-up" stopped the answer showing at all (2026-12-06).
   */
  const OWN_PAGES = /(^|\.)(google\.[a-z.]+|youtube\.com)$/.test(location.hostname);

  /** A pop-up of any wording: a dialog, or something floating above the page that isn't the page itself. */
  function overlay(el, style) {
    if (el.matches('[role="dialog"], [role="alertdialog"], [aria-modal="true"]')) {
      return true;
    }
    if (style.position !== "fixed" && style.position !== "sticky") {
      return false;
    }
    const rect = el.getBoundingClientRect();
    const area = (rect.width * rect.height) / (window.innerWidth * window.innerHeight);
    // The page's own frame can be fixed too, and fill the window: a pop-up covers only part of it and holds little of
    // the page's text (full-window pop-ups are dialogs, caught above).
    return area > 0.05 && area < 0.9 && (el.innerText || "").length < 1500;
  }

  const style = document.createElement("style");
  style.textContent = `
    /* Only in a window: a full page keeps its banners, so a cookie wall can be answered there (audit 2026-12-13). */
    :root[data-foundry-window] :is(${KNOWN.join(", ")}, [data-foundry-popup]) { display: none !important; }

    /* YouTube in a small window: no cramped top bar or chips (the full page keeps them). */
    @media (max-height: 560px) {
      ytm-mobile-topbar-renderer, #header-bar, ytm-chip-cloud-renderer, ytm-feed-filter-chip-bar-renderer,
      ytm-pivot-bar-renderer,
      [data-foundry-compact] { display: none !important; }
      ytm-app { padding-top: 0 !important; }
    }

    /* YouTube search results: no Shorts (owner, 2026-12-06). */
    ytm-reel-shelf-renderer, ytm-shorts-lockup-view-model, ytm-reel-item-renderer, [data-foundry-short] {
      display: none !important;
    }
  `;

  function isPopup(el) {
    const rect = el.getBoundingClientRect();
    if (rect.width === 0 || rect.height === 0 || rect.height > window.innerHeight * 0.9) {
      return false;
    }
    const text = (el.innerText || "").slice(0, 600);
    return text.length < 600 && POPUP_TEXT.test(text);
  }

  /**
   * Pop-ups are hidden only while the page is in a window: reader.js marks the page with data-foundry-window when the
   * app says it is one. Opened full screen, the mark goes, and the page gets its banners back, and the scroll lock a
   * banner had set, so a cookie prompt can be answered (it used to stay hidden on every page; audit 2026-12-13).
   * Judging "in a window" by the page's size looped with the reading view, which changes that size (froze the Group
   * view on the emulator, 2026-12-19).
   */
  const inWindow = () => !!document.documentElement?.hasAttribute("data-foundry-window");
  /**
   * Pages reader.js leaves alone (same list as its SKIP, except Google's AI answer, which it reads) never get the mark
   * from it: for them the window's size decides, which is safe there because no reading view changes their size.
   */
  const NO_READER =
    /(^|\.)(google\.[a-z.]+|claude\.ai|chatgpt\.com|openai\.com|youtube\.com|youtu\.be|vimeo\.com|dailymotion\.com|dai\.ly)$/
      .test(location.hostname) && new URLSearchParams(location.search).get("udm") !== "50";
  function markBySize() {
    if (NO_READER && document.documentElement) {
      document.documentElement.toggleAttribute("data-foundry-window", inPreview());
    }
  }
  window.addEventListener("resize", markBySize);
  new MutationObserver(() => {
    if (inWindow()) {
      tidy();
      watch();
      return;
    }
    stopWatching();
    for (const unlocked of document.querySelectorAll("[data-foundry-unlocked]")) {
      unlocked.style.removeProperty("overflow-y");
      unlocked.removeAttribute("data-foundry-unlocked");
    }
  }).observe(document.documentElement || document, { attributes: true, attributeFilter: ["data-foundry-window"] });

  function tidy() {
    if (!document.documentElement) {
      return;
    }
    if (!style.isConnected) {
      (document.head || document.documentElement).append(style);
    }
    if (!document.body) {
      return;
    }
    // Banners and sheets that float over the page and talk about cookies or the app.
    markBySize();
    // A page in normal browsing is left alone: nothing is looked at unless it is in a window (audit item 6).
    if (!inWindow()) {
      return;
    }
    const preview = inPreview();
    // Pop-ups are dialogs or sit near the top of the page, so only those are looked at (cheap on long pages).
    const candidates = new Set(document.body.querySelectorAll('[role="dialog"], [role="alertdialog"], [aria-modal="true"]'));
    (function near(parent, depth) {
      for (const child of parent.children) {
        if (child.matches("div, section, aside")) {
          candidates.add(child);
        }
        if (depth < 4) {
          near(child, depth + 1);
        }
      }
    })(document.body, 1);
    for (const el of candidates) {
      if (el.hasAttribute("data-foundry-popup")) {
        continue;
      }
      const style = getComputedStyle(el);
      const position = style.position;
      const floats = position === "fixed" || position === "sticky" || el.matches('[role="dialog"], [role="alertdialog"]');
      if ((floats && isPopup(el)) || (preview && !OWN_PAGES && overlay(el, style))) {
        el.setAttribute("data-foundry-popup", "");
      }
    }
    // A banner often locks scrolling while it is up; with it hidden, let the page scroll again.
    for (const root of inWindow() ? [document.documentElement, document.body] : []) {
      if (getComputedStyle(root).overflowY === "hidden" && document.querySelector("[data-foundry-popup]")) {
        root.style.setProperty("overflow-y", "auto", "important");
        root.setAttribute("data-foundry-unlocked", "");
      }
    }
    if (/(^|\.)youtube\.com$/.test(location.hostname) && location.pathname === "/results") {
      for (const link of document.querySelectorAll('a[href^="/shorts/"]')) {
        link.closest("ytm-video-with-context-renderer, ytm-compact-video-renderer, ytm-rich-item-renderer")
          ?.setAttribute("data-foundry-short", "");
      }
    }
  }

  /**
   * A YouTube video in a preview shows its thumbnail (owner, 2026-12-06: the U0l windows were a black player). The
   * picture covers the small window only; a full page is YouTube's own.
   */
  function videoThumbnail() {
    const youtube = /(^|\.)youtube\.com$/.test(location.hostname);
    const id = youtube && /(?:[?&]v=|\/shorts\/)([\w-]{11})/.exec(location.href);
    let thumb = document.querySelector("foundry-thumb");
    if (!id) {
      thumb?.remove();
      return;
    }
    if (!thumb) {
      thumb = document.createElement("foundry-thumb");
      document.documentElement.append(thumb);
    }
    thumb.style.cssText =
      "position:fixed;inset:0;z-index:2147483645;pointer-events:none;background:#000 center/contain no-repeat;" +
      `background-image:url("https://i.ytimg.com/vi/${id[1]}/hqdefault.jpg");` +
      "display:" + (inPreview() ? "block" : "none");
  }
  window.addEventListener("resize", videoThumbnail);
  // YouTube changes the address without loading a new page.
  window.addEventListener("yt-navigate-finish", videoThumbnail);

  let queued = false;
  const observer = new MutationObserver(() => {
    if (!queued) {
      queued = true;
      setTimeout(() => {
        queued = false;
        tidy();
      }, 700);
    }
  });
  // The page is watched for pop-ups for 30 s from when it is in a window (pop-ups come early), and not at all in
  // normal browsing, where it used to be watched on every page (audit item 6).
  let watching = 0;
  function watch() {
    if (watching || !document.documentElement) {
      return;
    }
    observer.observe(document.documentElement, { childList: true, subtree: true });
    watching = setTimeout(stopWatching, 30000);
  }
  function stopWatching() {
    observer.disconnect();
    clearTimeout(watching);
    watching = 0;
  }
  tidy();
  videoThumbnail();
  document.addEventListener("DOMContentLoaded", tidy);
  document.addEventListener("DOMContentLoaded", videoThumbnail);
  window.addEventListener("load", tidy);
  if (inWindow()) {
    watch();
  }
})();
