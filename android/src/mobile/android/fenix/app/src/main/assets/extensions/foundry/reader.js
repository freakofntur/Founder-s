/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

/* global Readability, isProbablyReaderable */

// Reader mode for the Group view's narrow windows. The app (FoundryReader.kt) tells each page over a native port
// whether its tab is showing in a Group view window: if so, and the page is an article Readability can read, the page
// is covered by a clean, centred reading view; when the tab is opened as a Page, the cover is removed again and the
// original page is back, untouched. Tabs the app doesn't know about never hear back, so nothing happens there.
"use strict";

(() => {
  if (window.top !== window || !/^https?:$/.test(location.protocol)) {
    return;
  }
  // AI answers, search results and video sites stay as they are.
  const SKIP = /(^|\.)(google\.[a-z.]+|claude\.ai|chatgpt\.com|openai\.com|youtube\.com|youtu\.be|vimeo\.com)$/;
  if (SKIP.test(location.hostname) || location.pathname === "/") {
    return;
  }

  const APP = "foundryReader";
  /** Tries to reach the app, waiting a little longer each time (about 45 s in all) in case it is still getting ready. */
  const MAX_TRIES = 9;

  let article; // undefined: not read yet; null: not an article
  let cover = null;
  let savedOverflow = "";
  let tries = 0;

  let port = null;
  let wanted = false;

  /**
   * This script runs as the page starts loading, so it reaches the app early (on a slow phone a heavy page can take
   * a long time to finish); Readability arrives with the page's content (document_end), so wait for both.
   */
  function whenReady(action) {
    if (document.readyState !== "loading" && typeof Readability !== "undefined" && document.body) {
      action();
    } else {
      setTimeout(() => whenReady(action), 250);
    }
  }

  /** How many times a page is looked at before it counts as not an article: content often arrives after the HTML. */
  const MAX_READS = 3;
  let reads = 0;

  function read() {
    if (article !== undefined) {
      return article;
    }
    reads++;
    const startedAt = Date.now();
    let found = null;
    let reason = "ok";
    try {
      if (isProbablyReaderable(document)) {
        found = new Readability(document.cloneNode(true)).parse();
        if (!found) {
          reason = "Readability found no article";
        }
      } else {
        reason = "not an article (isProbablyReaderable)";
      }
    } catch (e) {
      reason = "error: " + e;
    }
    const final = found || reads >= MAX_READS;
    // Tell the app, so the result shows in logcat (tag FoundryReader).
    port?.postMessage({
      type: "reader-result",
      reason: final ? reason : reason + ", trying again (" + reads + "/" + MAX_READS + ")",
      ms: Date.now() - startedAt,
      url: location.href,
    });
    if (final) {
      article = found;
    } else {
      // Look again once the page has fully loaded, and once more a little after that.
      const again = () => wanted && show();
      if (document.readyState !== "complete") {
        window.addEventListener("load", () => setTimeout(again, 500), { once: true });
      } else {
        setTimeout(again, 2000);
      }
    }
    return found;
  }

  function show() {
    if (cover || !read()) {
      return;
    }
    cover = document.createElement("foundry-reader");
    // Sized to the visual viewport (what the window shows), not "inset: 0": on pages wider than the window, such as
    // cdc.gov, the layout viewport is wider and the reading view was cut off on the right.
    cover.style.cssText =
      "position:fixed;left:0;top:0;width:100vw;height:100vh;z-index:2147483647;overflow-x:hidden;overflow-y:auto;" +
      "display:block;box-sizing:border-box;margin:0;padding:0;";
    const root = cover.attachShadow({ mode: "closed" });
    const style = document.createElement("style");
    style.textContent = `
      :host { background: #fff; color: #1d1b20; }
      @media (prefers-color-scheme: dark) { :host { background: #1d1b20; color: #e6e0e9; } a { color: #a8c7fa; } }
      /* Everything centred, paragraphs too (owner, 2026-12-05). */
      .page { box-sizing: border-box; width: 100%; max-width: 38em; margin: 0 auto; padding: 14px 12px 48px;
              text-align: center;
              font: 15px/1.55 Roboto, "Noto Sans", sans-serif; overflow-wrap: anywhere; }
      .page * { max-width: 100%; box-sizing: border-box; }
      ul, ol { padding-left: 0; list-style-position: inside; }
      pre, table { text-align: left; }
      h1 { text-align: center; font-size: 1.3em; line-height: 1.25; margin: 0.2em 0 0.3em; }
      .site { text-align: center; opacity: 0.65; font-size: 0.8em; margin-bottom: 1.2em; }
      img, video, figure, picture, svg { max-width: 100%; height: auto; display: block; margin: 12px auto; }
      figcaption { text-align: center; font-size: 0.85em; opacity: 0.75; }
      p { margin: 0 0 1em; }
      pre, table { display: block; overflow-x: auto; max-width: 100%; }
      a { color: #0b57d0; }
    `;
    const page = document.createElement("div");
    page.className = "page";
    const title = document.createElement("h1");
    title.textContent = article.title || document.title;
    const site = document.createElement("div");
    site.className = "site";
    site.textContent = article.siteName || location.hostname.replace(/^www\./, "");
    const body = document.createElement("div");
    body.innerHTML = article.content;
    tidy(body);
    page.append(title, site, body);
    root.append(style, page);
    savedOverflow = document.documentElement.style.overflow;
    document.documentElement.style.overflow = "hidden";
    document.documentElement.appendChild(cover);
    place();
    window.visualViewport?.addEventListener("resize", place);
    window.visualViewport?.addEventListener("scroll", place);
  }

  function place() {
    const viewport = window.visualViewport;
    if (!cover || !viewport) {
      return;
    }
    cover.style.left = viewport.offsetLeft + "px";
    cover.style.top = viewport.offsetTop + "px";
    cover.style.width = viewport.width + "px";
    cover.style.height = viewport.height + "px";
  }

  /**
   * Readability keeps some page furniture: "Skip to main content" links, screen-reader-only text and navigation. None
   * of it belongs in a reading view.
   */
  function tidy(root) {
    root
      .querySelectorAll('nav, [role="navigation"], .sr-only, .visually-hidden, .screen-reader-text, .skip-link')
      .forEach(node => node.remove());
    const furniture = /^(skip to|skip navigation|jump to|back to top|return to top)/i;
    for (const link of root.querySelectorAll("a")) {
      if (furniture.test(link.textContent.trim())) {
        const block = link.closest("p, li, div");
        (block && block.textContent.trim() === link.textContent.trim() ? block : link).remove();
      }
    }
  }

  function hide() {
    if (!cover) {
      return;
    }
    window.visualViewport?.removeEventListener("resize", place);
    window.visualViewport?.removeEventListener("scroll", place);
    cover.remove();
    cover = null;
    document.documentElement.style.overflow = savedOverflow;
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
      if (wanted) {
        whenReady(() => wanted && show());
      } else {
        hide();
      }
    });
    port.onDisconnect.addListener(() => {
      if (!heard && ++tries < MAX_TRIES) {
        setTimeout(connect, 1000 * tries);
      }
    });
  }

  connect();
})();
