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
    /\b(cookies?|consent|open (in )?(the )?app|get the (full )?(app|experience)|use the app|continue in (the )?app|download (the|our) app|see more in the app)\b/i;

  const style = document.createElement("style");
  style.textContent = `
    ${KNOWN.join(",\n    ")},
    [data-foundry-popup] { display: none !important; }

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
    // Pop-ups are dialogs or sit near the top of the page, so only those are looked at (cheap on long pages).
    const candidates = new Set(document.body.querySelectorAll('[role="dialog"], [role="alertdialog"]'));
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
      const position = getComputedStyle(el).position;
      const floats = position === "fixed" || position === "sticky" || el.matches('[role="dialog"], [role="alertdialog"]');
      if (floats && isPopup(el)) {
        el.setAttribute("data-foundry-popup", "");
      }
    }
    // A banner often locks scrolling while it is up; with it hidden, let the page scroll again.
    for (const root of [document.documentElement, document.body]) {
      if (getComputedStyle(root).overflowY === "hidden" && document.querySelector("[data-foundry-popup]")) {
        root.style.setProperty("overflow-y", "auto", "important");
      }
    }
    if (/(^|\.)youtube\.com$/.test(location.hostname) && location.pathname === "/results") {
      for (const link of document.querySelectorAll('a[href^="/shorts/"]')) {
        link.closest("ytm-video-with-context-renderer, ytm-compact-video-renderer, ytm-rich-item-renderer")
          ?.setAttribute("data-foundry-short", "");
      }
    }
  }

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
  tidy();
  document.addEventListener("DOMContentLoaded", tidy);
  window.addEventListener("load", tidy);
  observer.observe(document.documentElement, { childList: true, subtree: true });
  // Pop-ups come early; stop watching after a while so long pages don't pay for it.
  setTimeout(() => observer.disconnect(), 30000);
})();
