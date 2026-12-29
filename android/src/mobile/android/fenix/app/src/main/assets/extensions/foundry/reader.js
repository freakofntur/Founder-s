/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// How a page looks in a Group view window. The app (FoundryReader.kt) tells each page over a native port whether its
// tab is showing in a window: if so, the page itself is laid out at a phone's width and shrunk into the window, its
// sticky bars hidden, opened where the article starts and turned to match the browser's theme; opened as a Page it is
// the untouched page. No reading view (owner, 2026-12-29: "remove the reading mode", L0's included). Tabs the app
// doesn't know about never hear back, so nothing happens there.
"use strict";

(() => {
  if (window.top !== window || !/^https?:$/.test(location.protocol)) {
    return;
  }
  // Google (its AI answer in L0 included), AI sites and video sites show as they are.
  const SKIP = /(^|\.)(google\.[a-z.]+|claude\.ai|chatgpt\.com|openai\.com|youtube\.com|youtu\.be|vimeo\.com|dailymotion\.com|dai\.ly)$/;
  if (SKIP.test(location.hostname) || location.pathname === "/") {
    return;
  }

  const APP = "foundryReader";
  /** A tab that isn't a window never hears from the app: it stops trying after 6 tries (about 15 s). */
  const MAX_TRIES = 6;
  let tries = 0;
  let port = null;
  let wanted = false;
  /** "fit" (the page at a phone's width, shrunk into the window) or "page" (at the window's own width). */
  let mode = "fit";
  /** The page has been touched: it is no longer moved to where the article starts. */
  let touched = false;
  window.addEventListener("touchstart", () => (touched = true), { passive: true, capture: true });

  /** Runs [action] once the page has a body (this script runs as the page starts loading). */
  function whenReady(action) {
    if (document.readyState !== "loading" && document.body) {
      action();
    } else {
      setTimeout(() => whenReady(action), 250);
    }
  }

  // The app may register for this tab a moment after the page loaded: try again a few times, then stay quiet.
  function connect() {
    try {
      port = browser.runtime.connectNative(APP);
    } catch (e) {
      return;
    }
    let heard = false;
    port.onMessage.addListener(message => {
      heard = true;
      wanted = !!message.reader;
      // tidy.js hides pop-ups only in a window.
      document.documentElement?.toggleAttribute("data-foundry-window", wanted);
      mode = message.mode === "page" ? "page" : "fit";
      pageMode(wanted);
    });
    port.onDisconnect.addListener(() => {
      if (!heard && ++tries < MAX_TRIES) {
        setTimeout(connect, 1000 * tries);
      }
    });
  }

  /*
   * Page mode (owner, 2026-12-19: "reader mode is bloating… I just wanted to scroll down the header"): a window shows
   * the page itself, not a reading view. In a window its bars that stay on screen (a site's header, an app banner) are
   * hidden and it opens where the article starts, past the header; opened as a Page it is the untouched page at the
   * same line. "fit" also lays the page out at a phone's width and shrinks it into the window (like other browsers'
   * preview tiles), instead of at the window's own narrow width.
   */
  let pageStyle = null;
  let pageViewport = null;
  let pageJumped = false;
  function pageMode(on) {
    if (!pageStyle) {
      pageStyle = document.createElement("style");
      // A page whose colours clash with the browser's theme (a white page in dark Foundry) is turned over in a
      // window, its pictures and videos turned back (owner, 2026-12-19: "make sure their dark or light theme match
      // the browser").
      pageStyle.textContent =
        ":root[data-foundry-window] [data-foundry-bar] { display: none !important; }" +
        ":root[data-foundry-window][data-foundry-flip] { filter: invert(1) hue-rotate(180deg) !important; }" +
        ":root[data-foundry-window][data-foundry-flip] :is(img, video, picture, canvas, iframe, svg image," +
        " [style*='background-image']) { filter: invert(1) hue-rotate(180deg) !important; }";
      (document.head || document.documentElement).appendChild(pageStyle);
    }
    const meta = document.querySelector('meta[name="viewport"]');
    if (!on) {
      if (pageViewport !== null && meta) {
        meta.setAttribute("content", pageViewport);
        pageViewport = null;
      }
      return;
    }
    if (mode === "fit" && meta && pageViewport === null) {
      pageViewport = meta.getAttribute("content") || "";
      meta.setAttribute("content", "width=" + PHONE_WIDTH);
    }
    const tidy = () => {
      if (!wanted) {
        return;
      }
      markBars();
      matchTheme();
      if (!pageJumped && !touched && window.scrollY < 4) {
        const start = articleStart();
        if (start) {
          pageJumped = true;
          window.scrollTo(0, window.scrollY + start.getBoundingClientRect().top - 8);
        }
      }
    };
    whenReady(tidy);
    window.addEventListener("load", () => setTimeout(tidy, 300), { once: true });
    if (!pageMode.watching) {
      pageMode.watching = true;
      let queued = false;
      let lastMarked = 0;
      const report = () => {
        queued = false;
        tellEdges();
        // Bars some sites add once the page is scrolled (a back-to-top button, a share bar): hidden as they come.
        if (wanted && Date.now() - lastMarked > 1000) {
          lastMarked = Date.now();
          markBars();
        }
      };
      window.addEventListener("scroll", () => queued || ((queued = true), requestAnimationFrame(report)), { passive: true });
      window.addEventListener("resize", report, { passive: true });
    }
    setTimeout(tellEdges, 500);
  }

  /** Tells the app whether the page is scrolled to its top and its bottom (U2's stack moves on from there). */
  let toldEdges = "";
  function tellEdges() {
    const view = window.visualViewport;
    const top = (view ? view.pageTop : window.scrollY) <= 2;
    const seen = view ? view.pageTop + view.height : window.scrollY + window.innerHeight;
    const bottom = seen >= document.documentElement.scrollHeight - 2;
    const now = top + "," + bottom;
    if (now !== toldEdges) {
      toldEdges = now;
      port?.postMessage({ type: "edges", top, bottom });
    }
  }

  /** Whether the page's own background is light, by its body's (or the page's) colour; white if it sets none. */
  function pageIsLight() {
    for (const el of [document.body, document.documentElement]) {
      const colour = el && getComputedStyle(el).backgroundColor;
      const parts = (colour || "").match(/[\d.]+/g);
      if (parts && parts.length >= 3 && (parts.length < 4 || Number(parts[3]) > 0.5)) {
        const [r, g, b] = parts.map(Number);
        return 0.299 * r + 0.587 * g + 0.114 * b > 140;
      }
    }
    return true;
  }

  function matchTheme() {
    const dark = window.matchMedia("(prefers-color-scheme: dark)").matches;
    document.documentElement.toggleAttribute("data-foundry-flip", dark === pageIsLight());
  }

  /** The width a phone lays pages out at, for "fit". */
  const PHONE_WIDTH = 390;

  /** Bars that stay put at the top or bottom while the page scrolls: a site's header, an "open in app" banner. */
  function markBars() {
    for (const el of document.body?.querySelectorAll("*") || []) {
      const position = getComputedStyle(el).position;
      if (position !== "fixed" && position !== "sticky") {
        continue;
      }
      const box = el.getBoundingClientRect();
      if (box.height > 0 && box.height < window.innerHeight * 0.4) {
        el.setAttribute("data-foundry-bar", "");
      }
    }
  }

  /** Where the article starts: its heading, or the main part of the page. */
  function articleStart() {
    const heading = document.querySelector("article h1, main h1, [role=main] h1, h1");
    if (heading && heading.getBoundingClientRect().height > 0) {
      return heading;
    }
    return document.querySelector("article, main, [role=main]");
  }

  connect();
})();
