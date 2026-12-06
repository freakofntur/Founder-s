/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

/**
 * Foundry: reads the sources that Google's AI answer (AI Mode, udm=50) cites, in the order they appear, and sends
 * them to the app. The answer streams in, so this checks every couple of seconds and sends again whenever the list
 * grows and has held still for one check.
 */
(function () {
  // Run once per page, even if the script is injected twice.
  if (window.foundryAiModeRunning) {
    return;
  }
  window.foundryAiModeRunning = true;
  const params = new URLSearchParams(location.search);
  if (params.get("foundry") === "u1") {
    fitResults();
    return;
  }
  if (params.get("udm") !== "50") {
    return;
  }
  const query = params.get("q") || "";
  const TICK_MS = 1500;
  const GIVE_UP_MS = 180000;
  /** The answer counts as finished once its list of sources has held still for this many checks. */
  const STILL_TICKS = 4;
  const started = Date.now();
  let sentCount = -1;

  function isGoogleHost(host) {
    return /(^|\.)(google\.[a-z.]+|gstatic\.com|googleusercontent\.com|googleapis\.com|googleadservices\.com|doubleclick\.net)$/.test(
      host
    );
  }

  function unwrap(href) {
    try {
      const url = new URL(href, location.href);
      if (isGoogleHost(url.hostname) && url.pathname === "/url") {
        return url.searchParams.get("q") || url.searchParams.get("url");
      }
      return url.href;
    } catch (e) {
      return null;
    }
  }

  function kindOf(url) {
    const host = url.hostname.replace(/^www\.|^m\./, "");
    const path = url.pathname;
    if (
      (host === "youtube.com" && (path === "/watch" || path.startsWith("/shorts/"))) ||
      host === "youtu.be" ||
      host === "vimeo.com" ||
      (host === "tiktok.com" && path.includes("/video/")) ||
      // Instagram posts and reels are pictures or clips: media for U1, not pages (owner, 2026-12-06).
      (host === "instagram.com" && /^\/(p|reels?|tv)\//.test(path)) ||
      (host === "facebook.com" && /^\/(reel|watch|[^/]+\/videos)\b/.test(path))
    ) {
      return "video";
    }
    if (/\.(jpe?g|png|webp|gif|avif)$/i.test(path)) {
      return "image";
    }
    return "page";
  }

  function titleOf(anchor) {
    const label = anchor.getAttribute("aria-label") || anchor.textContent || "";
    return label.replace(/\s+/g, " ").trim().slice(0, 140);
  }

  /** Thumbnails and other files the answer's data mentions that are not sources. */
  function isNoise(url) {
    return (
      /(^|\.)(ytimg\.com|ggpht\.com|fbcdn\.net|twimg\.com)$/.test(url.hostname) ||
      url.hostname === "lookaside.instagram.com" ||
      url.pathname === "/"
    );
  }

  /** Page parts that are never part of the answer: Google's own header, menus, footer and forms. */
  const NOT_ANSWER = 'header, nav, footer, form, [role="navigation"], [role="banner"], [role="contentinfo"]';

  /** Whether [anchor] sits in the answer: after the question bubble and outside Google's own page parts. */
  function inAnswer(anchor, bubble) {
    if (anchor.closest(NOT_ANSWER)) {
      return false;
    }
    return !bubble || !!(bubble.compareDocumentPosition(anchor) & Node.DOCUMENT_POSITION_FOLLOWING);
  }

  /** The addresses in one of AI Mode's data comments, in order. */
  function addressesIn(data, via, into) {
    const text = data.replace(/&quot;/g, '"').replace(/&amp;/g, "&");
    for (const match of text.matchAll(/"(https?:[^"]+)"/g)) {
      try {
        into.push({ href: JSON.parse('"' + match[1] + '"'), title: "", via });
      } catch (e) {}
    }
  }

  /**
   * AI Mode keeps its sources as escaped JSON in HTML comments. Each citation chip has one next to it
   * (`<!--TgQPHd|||…-->`), in the order the answer cites them ("citation"). The source list at the end of the answer
   * has its own comment with a different marker (`<!--TgQPHd|G2s0G|…-->` on 2026-12-05; "list"), taken after the
   * citations (owner, 2026-12-05). Duplicates are dropped later. Only if there is no data at all (Google changed
   * the format) do plain links inside the answer count ("link").
   */
  function addressesInOrder() {
    const citations = [];
    const list = [];
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_COMMENT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const data = node.data;
      if (!data.includes("http")) {
        continue;
      }
      if (data.includes("|||")) {
        addressesIn(data, "citation", citations);
      } else if (data.startsWith("TgQPHd")) {
        addressesIn(data, "list", list);
      }
    }
    const found = shownVideos().concat(citations, list, answerVideos());
    if (found.length > 0) {
      return found;
    }
    const bubble = questionBubble();
    for (const anchor of document.querySelectorAll("a[href]")) {
      if (inAnswer(anchor, bubble)) {
        found.push({ href: anchor.getAttribute("href"), title: titleOf(anchor), via: "link" });
      }
    }
    return found;
  }

  /**
   * The videos the answer actually shows, read from their YouTube thumbnails after the question bubble. Google's
   * data also lists videos it doesn't show; the ones on screen come first (owner, 2026-12-06: "always prioritise
   * the AI results").
   */
  function shownVideos() {
    const bubble = questionBubble();
    const videos = [];
    for (const img of document.querySelectorAll("img")) {
      const src = img.currentSrc || img.getAttribute("src") || img.getAttribute("data-src") || "";
      const id = /ytimg\.com\/vi(?:_webp)?\/([\w-]{11})\//.exec(src);
      if (id && inAnswer(img, bubble)) {
        videos.push({ href: "https://www.youtube.com/watch?v=" + id[1], title: "", via: "shown" });
      }
    }
    return videos;
  }

  /**
   * Every video address anywhere in the answer (its links, attributes and data, after the question bubble), for
   * videos the answer links to without citing them, like a clip in a list of links (owner, 2026-12-06: Shane Gillis's
   * Tires clip was linked in the answer but never reached U1). They come after the cited sources.
   */
  function answerVideos() {
    const html = document.body.innerHTML;
    const at = query ? html.toLowerCase().lastIndexOf(query.trim().toLowerCase()) : -1;
    if (at < 0) {
      return [];
    }
    const text = html
      .slice(at)
      .replace(/\\u003d/gi, "=")
      .replace(/\\u0026/gi, "&")
      .replace(/\\\//g, "/")
      .replace(/&amp;/g, "&");
    const videos = [];
    const youtube = /(?:youtube\.com\/(?:watch\?v=|shorts\/|embed\/)|youtu\.be\/)([\w-]{11})/g;
    for (const match of text.matchAll(youtube)) {
      videos.push({ href: "https://www.youtube.com/watch?v=" + match[1], title: "", via: "answer" });
    }
    const social = /https?:\/\/(?:www\.|m\.)?(?:tiktok|instagram|facebook)\.com\/[^\s"'<>\\]+/g;
    for (const match of text.matchAll(social)) {
      try {
        if (kindOf(new URL(match[0])) === "video") {
          videos.push({ href: match[0], title: "", via: "answer" });
        }
      } catch (e) {}
    }
    return videos;
  }

  /**
   * U1u0, Google Images (marked foundry=u1 by the app), as a reading-style view in small windows: everything above
   * the first result (logo, search box, tabs, chips) is marked, and tidy.js hides it while the window is small, so
   * the full page keeps it (owner, 2026-12-06: "make sure u1u0 is in reader mode in preview").
   */
  function fitResults() {
    function fit() {
      if (!document.body) {
        return;
      }
      const first = [...document.images].find(img => img.clientWidth >= 60 && img.clientHeight >= 40);
      if (!first) {
        return;
      }
      for (let node = first; node && node !== document.body; node = node.parentElement) {
        for (let before = node.previousElementSibling; before; before = before.previousElementSibling) {
          if (!before.matches("script, style, link, meta")) {
            before.setAttribute("data-foundry-compact", "");
          }
        }
      }
      if (window.innerHeight <= 560) {
        window.scrollTo(0, 0);
      }
    }
    for (const delay of [500, 1500, 3500, 7000]) {
      setTimeout(fit, delay);
    }
  }

  /**
   * YouTube redirects www to m on phones, and Foundry's "open in the YouTube app?" check stops that redirect in a
   * window that isn't the selected tab, so go straight to the mobile site.
   */
  function mobileYouTube(url) {
    if (url.hostname === "youtu.be") {
      const id = url.pathname.slice(1);
      url.href = "https://m.youtube.com/watch?v=" + id + url.search.replace(/^\?/, "&");
    } else if (url.hostname === "youtube.com" || url.hostname === "www.youtube.com") {
      url.hostname = "m.youtube.com";
    }
  }

  function collect() {
    const seen = new Set();
    const sources = [];
    for (const { href: raw, title, via } of addressesInOrder()) {
      const href = unwrap(raw);
      if (!href || !/^https?:/.test(href)) {
        continue;
      }
      const url = new URL(href);
      if (isGoogleHost(url.hostname) || isNoise(url)) {
        continue;
      }
      url.hash = "";
      mobileYouTube(url);
      const key = url.href;
      if (seen.has(key)) {
        continue;
      }
      seen.add(key);
      sources.push({ url: key, title, kind: kindOf(url), via });
    }
    return sources;
  }

  let lastCount = -1;
  let stillTicks = 0;
  let scrolled = false;

  /** The question bubble: the last piece of text on the page that is exactly the query. */
  function questionBubble() {
    const wanted = query.trim().toLowerCase();
    if (!wanted) {
      return null;
    }
    let last = null;
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (node.data.trim().toLowerCase() === wanted) {
        last = node.parentElement;
      }
    }
    return last;
  }

  function scrollerOf(element) {
    for (let el = element.parentElement; el && el !== document.body; el = el.parentElement) {
      const overflow = getComputedStyle(el).overflowY;
      if ((overflow === "auto" || overflow === "scroll") && el.scrollHeight > el.clientHeight) {
        return el;
      }
    }
    return null;
  }

  /** The bottom of Google's header bar, which stays fixed at the top while the answer scrolls under it. */
  function headerBottom() {
    for (let el = document.elementFromPoint(innerWidth / 2, 2); el; el = el.parentElement) {
      const position = getComputedStyle(el).position;
      if (position === "fixed" || position === "sticky") {
        return el.getBoundingClientRect().bottom;
      }
    }
    return 0;
  }

  /**
   * In the Group view's short L0 window, Google's header and its "Ask anything" bar fill most of the space, and the
   * answer sat just out of sight below the question, so the window looked blank. Once the answer is in, scroll so it
   * starts right under the header: once, and only if nobody has scrolled the page yet.
   */
  function scrollToAnswer() {
    if (scrolled) {
      return;
    }
    const bubble = questionBubble();
    if (!bubble) {
      return;
    }
    scrolled = true;
    const scroller = scrollerOf(bubble);
    const position = scroller ? scroller.scrollTop : window.scrollY;
    if (position > 10) {
      return;
    }
    const delta = bubble.getBoundingClientRect().bottom - headerBottom();
    if (delta <= 0) {
      return;
    }
    if (scroller) {
      scroller.scrollTop += delta;
    } else {
      window.scrollBy(0, delta);
    }
  }

  function send(sources, done) {
    sentCount = sources.length;
    browser.runtime.sendNativeMessage("foundry", { type: "aimode-sources", query, sources, done });
  }

  /**
   * Sends the sources as soon as the answer cites some, and again whenever the list grows, so the first windows fill
   * while the answer is still streaming (the app only ever adds windows after the ones it has). When the list has held
   * still for a few checks, or at the give-up, it sends a last time with `done`.
   */
  function tick() {
    const sources = collect();
    stillTicks = sources.length === lastCount ? stillTicks + 1 : 0;
    lastCount = sources.length;
    const finished = sources.length > 0 && stillTicks >= STILL_TICKS;
    const timedOut = Date.now() - started >= GIVE_UP_MS;
    if (finished || timedOut) {
      send(sources, true);
      scrollToAnswer();
      return;
    }
    if (sources.length > 0 && sources.length !== sentCount) {
      send(sources, false);
    }
    setTimeout(tick, TICK_MS);
  }

  setTimeout(tick, TICK_MS);
})();
