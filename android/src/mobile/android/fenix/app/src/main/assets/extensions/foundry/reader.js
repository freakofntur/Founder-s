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
  // Google's AI answer (AI Mode, udm=50) gets its own reading view: just the answer, without Google's header, tabs
  // and question bubble (owner, 2026-12-05). Other AI answers, search results and video sites stay as they are.
  const params = new URLSearchParams(location.search);
  const AI_MODE = /(^|\.)google\.[a-z.]+$/.test(location.hostname) && params.get("udm") === "50";
  const SKIP = /(^|\.)(google\.[a-z.]+|claude\.ai|chatgpt\.com|openai\.com|youtube\.com|youtu\.be|vimeo\.com)$/;
  if (!AI_MODE && (SKIP.test(location.hostname) || location.pathname === "/")) {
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
  /** The reading view's content (its shadow root is closed), for keeping the reading position. */
  let coverPage = null;
  let refresh = null;
  const AI_REFRESH_MS = 2000;

  /*
   * Lite mode (owner, 2026-12-06: "render the reader view before the page"). A page that starts loading in a Group view
   * window is stopped straight away: none of its scripts, styles, ads or pictures load. Only its HTML is fetched,
   * Readability reads it, and the reading view shows just the text and the article's own pictures. Opening the window
   * as a Page loads the full page (much of it now from the cache) at the line the reading view was on.
   */
  let lite = false;
  const FULL_KEY = "foundry-full";

  /** What the last lite view asked of the full page: {url, anchor}. Kept in the tab's own session storage. */
  function remembered() {
    try {
      const saved = JSON.parse(sessionStorage.getItem(FULL_KEY) || "null");
      return saved && saved.url === location.href ? saved : null;
    } catch (e) {
      return null;
    }
  }

  /** Loads the full page, at [anchor] if given. Returns false if it can't be remembered (so lite mode won't loop). */
  function goFull(anchor) {
    try {
      sessionStorage.setItem(FULL_KEY, JSON.stringify({ url: location.href, anchor }));
      if (!remembered()) {
        return false;
      }
    } catch (e) {
      return false;
    }
    location.reload();
    return true;
  }

  function canGoLite() {
    if (AI_MODE || lite || cover || article !== undefined || document.readyState === "complete" || remembered()) {
      return false;
    }
    try {
      sessionStorage.setItem(FULL_KEY + "-test", "1");
      return sessionStorage.getItem(FULL_KEY + "-test") === "1";
    } catch (e) {
      return false;
    }
  }

  /**
   * The page's HTML. The stopped page's own download can hold the cache entry for a while, so a first try that waits
   * too long is given up and the page fetched again past the cache (seen on the emulator: blank windows, 2026-12-09).
   */
  async function fetchPage() {
    // Past the cache straight away: waiting on the stopped page's cache entry cost ~4 s on the emulator.
    for (const [cache, ms] of [["no-store", 12000]]) {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), ms);
      try {
        const response = await fetch(location.href, { credentials: "include", cache, signal: controller.signal });
        const bytes = await response.arrayBuffer();
        clearTimeout(timer);
        return bytes;
      } catch (e) {
        clearTimeout(timer);
      }
    }
    throw new Error("page didn't arrive");
  }

  async function goLite() {
    lite = true;
    const parsed = document.readyState !== "loading";
    window.stop();
    const startedAt = Date.now();
    let found = null;
    let reason = "lite";
    try {
      let doc;
      if (parsed) {
        tagBlocks(document);
        doc = document.cloneNode(true);
      } else {
        const bytes = await fetchPage();
        let html;
        try {
          html = new TextDecoder(document.characterSet || "utf-8").decode(bytes);
        } catch (e) {
          html = new TextDecoder().decode(bytes);
        }
        doc = new DOMParser().parseFromString(html, "text/html");
        if (!doc.querySelector("base[href]")) {
          const base = doc.createElement("base");
          base.href = location.href;
          doc.head.prepend(base);
        }
      }
      if (!parsed) {
        tagBlocks(doc);
      }
      found = new Readability(doc).parse();
      if (!found) {
        reason = "lite: Readability found no article";
      }
    } catch (e) {
      reason = "lite error: " + e;
    }
    port?.postMessage({ type: "reader-result", reason, ms: Date.now() - startedAt, url: location.href });
    if (found) {
      article = found;
      if (wanted) {
        show();
        return;
      }
    }
    // Not an article, or the window was opened meanwhile: the full page, as usual.
    goFull(null);
  }

  /** The full page opened from a lite view goes to the line the reading view was on. */
  const fromLite = remembered();
  if (fromLite && fromLite.anchor) {
    const goToAnchor = () => {
      if (document.body) {
        tagBlocks(document);
      }
      const same = document.body && findIn(document.body, fromLite.anchor);
      if (same && !cover) {
        window.scrollTo(0, window.scrollY + same.getBoundingClientRect().top + offsetIn(same, fromLite.anchor));
      }
    };
    document.addEventListener("DOMContentLoaded", goToAnchor, { once: true });
    window.addEventListener("load", () => setTimeout(goToAnchor, 100), { once: true });
    try {
      sessionStorage.setItem(FULL_KEY, JSON.stringify({ url: location.href, anchor: null }));
    } catch (e) {}
  }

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

  /** The question bubble of the AI answer: the last text on the page that is exactly the query. */
  function questionElement(query) {
    const wanted = query.trim().toLowerCase();
    let last = null;
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      // The bubble is the query on its own, not the same word inside the answer's sentences ("A duck is…").
      if (node.data.trim().toLowerCase() === wanted && node.parentElement && !besideWords(node.parentElement)) {
        last = node.parentElement;
      }
    }
    return last;
  }

  /**
   * Google's AI answer as an article: the part of the conversation that holds the question, without the question,
   * buttons, icons and the "Ask anything" box. Null until the answer has some text.
   */
  function aiAnswer() {
    const query = params.get("q") || "";
    const question = query && questionElement(query);
    if (!question) {
      return null;
    }
    // Climb from the question to the biggest block that still holds only this conversation: stop below the block that
    // also holds the "Ask anything" box or Google's tab links (Images, Videos…). Stopping at the first block with
    // some text kept only the answer's first paragraph (owner, 2026-12-06).
    // Google's tab bar is several udm= links together; a single one can be the answer's own "more images" link.
    const outside = el =>
      !!el.querySelector('textarea, input[type="text"], [role="navigation"]') ||
      el.querySelectorAll('a[href*="udm="]').length >= 3;
    let turn = question;
    while (turn.parentElement && turn.parentElement !== document.body && !outside(turn.parentElement)) {
      turn = turn.parentElement;
    }
    if (turn === question || turn.innerText.length < question.textContent.length + 120) {
      return null;
    }
    question.setAttribute("data-foundry-question", "");
    const copy = turn.cloneNode(true);
    // Styles and scripts first: Google puts a <style> block inside its word chips, and its CSS text made "duck"
    // look like a long chip, so the word was dropped ("A  is a common name…", owner, 2026-12-06).
    copy.querySelectorAll("style, script, noscript").forEach(node => node.remove());
    // A word chip Google builds as a block ("A / duck / is a common name…" on three lines) flows with its sentence.
    for (const block of copy.querySelectorAll("div")) {
      if (besideWords(block) && plainText(block).length < 80) {
        const inline = document.createElement("span");
        inline.append(...block.childNodes);
        block.replaceWith(inline);
      }
    }
    // Names and terms in the answer are buttons too ("Mallard"): keep their words. Source chips (a site icon, "+1")
    // and real controls go.
    for (const node of copy.querySelectorAll('button, [role="button"]')) {
      const words = node.textContent.trim();
      // A source chip shows a site logo (an image) or "+1"; a word with just an icon ("duck ⓘ") keeps its word.
      const chip = node.querySelector("img") || /\+\d+$/.test(words) || words.length === 0 || words.length > 80;
      if (chip) {
        node.remove();
      } else {
        node.replaceWith(document.createTextNode(node.textContent));
      }
    }
    copy.querySelectorAll("svg, form, input, textarea, script, style, noscript").forEach(node => node.remove());
    // Google's own highlight of the key sentence, and its "[Highlight start]" markers for screen readers.
    // Highlights read as bold, never yellow (owner, 2026-12-06): Google's <mark>s, and any text it colours in
    // with a background.
    copy.querySelectorAll("mark").forEach(node => {
      const bold = document.createElement("b");
      bold.append(...node.childNodes);
      node.replaceWith(bold);
    });
    for (const node of copy.querySelectorAll('[style*="background"]')) {
      node.style.removeProperty("background");
      node.style.removeProperty("background-color");
      node.style.fontWeight = "bold";
    }
    const markers = document.createTreeWalker(copy, NodeFilter.SHOW_TEXT);
    for (let text = markers.nextNode(); text; text = markers.nextNode()) {
      text.data = text.data.replace(/\[Highlight (start|end)\]\s*/gi, "");
    }
    // The question bubble and its labels go ("You said: duck", the time it was asked); the same word inside a
    // sentence ("A duck is…") stays.
    copy.querySelectorAll("[data-foundry-question]").forEach(node => node.remove());
    for (const node of copy.querySelectorAll("*")) {
      const text = node.textContent.trim();
      const alone = text.toLowerCase() === query.trim().toLowerCase() && !besideWords(node);
      const label = text.length < query.length + 20 && (/^You said:/i.test(text) || /^\d{1,2}:\d{2}\s?(AM|PM)?$/i.test(text));
      if (alone || label) {
        node.remove();
      }
    }
    // Google's labels for screen readers ("Searching", "AI Mode reply for …") are not part of the answer.
    for (const node of copy.querySelectorAll("*")) {
      const text = node.textContent.trim();
      if (/^(searching|thinking)\b/i.test(text) && text.length < 40) {
        node.remove();
      } else if (/^AI Mode (reply|response|answer)\b/i.test(text) && text.length < query.length + 40) {
        node.remove();
      }
    }
    sourcesToEnd(copy);
    return { title: query, siteName: "Google AI answer", content: copy.innerHTML };
  }

  /**
   * Whether [el] has words right beside it, as a word in a sentence does ("A <b>duck</b> is…"); the question bubble
   * stands alone, with only other blocks (a time, buttons) around it. Wrappers holding just [el]'s own text are
   * skipped first, since Google nests words several layers deep.
   */
  function besideWords(el) {
    let word = el;
    while (word.parentElement && plainText(word.parentElement) === plainText(word)) {
      word = word.parentElement;
    }
    const around = word.parentElement;
    if (!around) {
      return false;
    }
    const INLINE = /^(A|B|I|EM|STRONG|SPAN|MARK|CODE|SUP|SUB|U|SMALL)$/;
    return [...around.childNodes].some(node => {
      if (node === word) {
        return false;
      }
      if (node.nodeType === Node.TEXT_NODE) {
        return /\w/.test(node.data);
      }
      return node.nodeType === Node.ELEMENT_NODE && INLINE.test(node.tagName) && /\w/.test(plainText(node));
    });
  }

  /** The words in [el], leaving out <style> and <script> text (Google hides CSS inside its word chips). */
  function plainText(el) {
    let text = "";
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (!node.parentElement?.closest("style, script, noscript")) {
        text += node.data;
      }
    }
    return text.trim();
  }

  /** Whether [el] sits inside running text: one of its nearest few ancestors has clearly more words than it does. */
  function inSentence(el, levels = 5) {
    const own = el.textContent.trim().length;
    let up = el.parentElement;
    for (let level = 0; up && level < levels; level++, up = up.parentElement) {
      if (up.textContent.trim().length - own >= 20) {
        return true;
      }
    }
    return false;
  }

  /** A short block that is mostly a link or a picture: a source card, chip or thumbnail, not part of the answer. */
  function isCard(el) {
    if (el.matches("p, li, h1, h2, h3, h4, h5, h6, table, blockquote")) {
      return false;
    }
    return el.textContent.trim().length <= 160 && (el.matches("a[href], img") || !!el.querySelector("a[href], img"));
  }

  /**
   * Moves the answer's source cards, link chips and image strips after the answer text, under "Sources", so the view
   * starts with the answer (owner, 2026-12-06).
   */
  function sourcesToEnd(copy) {
    const blocks = [];
    for (const el of copy.querySelectorAll("*")) {
      if (blocks.some(block => block.contains(el))) {
        continue;
      }
      const kids = [...el.children];
      const strip = kids.length >= 2 && kids.every(isCard);
      // A link inside a sentence (a name, a term) stays where it is; only a link standing on its own moves.
      const lone = el.matches("a[href]") && !el.closest("p, li") && !inSentence(el) && isCard(el);
      if (strip || lone) {
        blocks.push(el);
      }
    }
    if (blocks.length === 0) {
      return;
    }
    const tail = document.createElement("div");
    const heading = document.createElement("h2");
    heading.textContent = "Sources";
    tail.append(heading, ...blocks);
    copy.append(tail);
  }

  function read() {
    if (AI_MODE) {
      // The answer streams in, so it is read afresh each time.
      return aiAnswer();
    }
    if (article !== undefined) {
      return article;
    }
    reads++;
    const startedAt = Date.now();
    let found = null;
    let reason = "ok";
    try {
      if (isProbablyReaderable(document)) {
        tagBlocks(document);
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
    if (cover) {
      return;
    }
    if (!read()) {
      if (AI_MODE) {
        // The answer hasn't arrived yet: look again shortly.
        setTimeout(() => wanted && show(), AI_REFRESH_MS);
      } else {
        // Not an article (at least not yet): show the page itself.
        removeCurtain();
      }
      return;
    }
    // Where the page was scrolled to, so the reading view opens at the same place (owner, 2026-12-06).
    const fromPage = pageSeen ? lastPageAnchor : pageAnchor();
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
      mark { background: none; color: inherit; font-weight: bold; }
      /* Blocks inside a word or link (Google's chips) flow with the sentence. */
      span div, a div, b div, strong div, em div { display: inline; }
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
    coverPage = page;
    page.className = "page";
    const title = document.createElement("h1");
    const site = document.createElement("div");
    site.className = "site";
    const body = document.createElement("div");
    const found = AI_MODE ? read() : article;
    body.innerHTML = found.content;
    tidy(body);
    title.textContent = found.title || document.title;
    site.textContent = found.siteName || location.hostname.replace(/^www\./, "");
    page.append(title, site, body);
    if (AI_MODE) {
      // Follow the answer while it streams in.
      let shown = body.innerHTML.length;
      refresh = setInterval(() => {
        const now = aiAnswer();
        if (now && now.content.length !== shown) {
          shown = now.content.length;
          body.innerHTML = now.content;
          tidy(body);
        }
      }, AI_REFRESH_MS);
    }
    root.append(style, page);
    savedOverflow = document.documentElement.style.overflow;
    document.documentElement.style.overflow = "hidden";
    document.documentElement.appendChild(cover);
    removeCurtain();
    place();
    const same = fromPage && findIn(page, fromPage);
    if (same) {
      cover.scrollTop = same.getBoundingClientRect().top - cover.getBoundingClientRect().top + offsetIn(same, fromPage);
    }
    // The reading view now starts where the page was; until it is scrolled, that is its position.
    lastReaderAnchor = fromPage && same ? fromPage : null;
    readerSeen = true;
    cover.addEventListener("scroll", noteReader, { passive: true });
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

  /** The paragraphs, headings and items a reading position is kept by. */
  const BLOCKS = "p, li, h1, h2, h3, h4, h5, blockquote, td, figcaption";

  /**
   * Where a reading position is: the block at the top edge, and how far into it (0 = its top, 1 = its bottom), so a
   * round trip page → reading view → page lands on the same line instead of creeping down a block each time.
   */
  function anchorOf(block, top) {
    const rect = block.getBoundingClientRect();
    const ratio = rect.height > 0 ? Math.min(Math.max((top - rect.top) / rect.height, 0), 1) : 0;
    return { id: block.getAttribute("data-fid"), text: block.textContent.trim().replace(/\s+/g, " ").slice(0, 60), ratio };
  }

  /**
   * Numbers every paragraph-like block, so the reading view (made from a copy) and the page share each block's number
   * and a position is found by the very same block, not just by similar text. Cheap: one attribute per block.
   */
  function tagBlocks(doc) {
    let i = 0;
    for (const block of doc.querySelectorAll(BLOCKS)) {
      block.setAttribute("data-fid", String(i++));
    }
  }

  /**
   * Positions are noted while they are read, at full size: by the time the window changes size (page ↔ Group view)
   * the text has already reflowed, and reading the position then landed a block or more off.
   */
  let lastPageAnchor = null;
  let pageSeen = false;
  let lastReaderAnchor = null;
  let readerSeen = false;
  let noteTimer = 0;
  const FULL_WIDTH = () => window.innerWidth >= screen.width * 0.85;

  window.addEventListener(
    "scroll",
    () => {
      clearTimeout(noteTimer);
      noteTimer = setTimeout(() => {
        if (!cover && !wanted && FULL_WIDTH()) {
          lastPageAnchor = pageAnchor();
          pageSeen = true;
        }
      }, 150);
    },
    { passive: true },
  );

  /** Called as the reading view scrolls (its own scroll container). */
  function noteReader() {
    clearTimeout(noteTimer);
    noteTimer = setTimeout(() => {
      if (cover && wanted && !FULL_WIDTH()) {
        lastReaderAnchor = readerAnchor();
        readerSeen = true;
      }
    }, 150);
  }

  /** The reading view's position; null at the very top. */
  function readerAnchor() {
    if (!cover || !coverPage || cover.scrollTop < 20) {
      return null;
    }
    const top = cover.getBoundingClientRect().top;
    for (const block of coverPage.querySelectorAll(BLOCKS)) {
      if (block.getBoundingClientRect().bottom > top + 1 && block.textContent.trim().length > 10) {
        return anchorOf(block, top);
      }
    }
    return null;
  }

  /** The page's position; null at the very top. */
  function pageAnchor() {
    if (window.scrollY < 20) {
      return null;
    }
    for (const x of [0.5, 0.3, 0.7]) {
      for (const y of [2, 30, 60, 100]) {
        const block = document.elementFromPoint(window.innerWidth * x, y)?.closest(BLOCKS);
        if (block && block.textContent.trim().length > 10) {
          return anchorOf(block, 0);
        }
      }
    }
    return null;
  }

  /** The block in [root] whose text starts like [anchor]'s. */
  function findIn(root, anchor) {
    const needle = anchor.text.slice(0, 40);
    if (anchor.id != null) {
      const same = root.querySelector('[data-fid="' + anchor.id + '"]');
      if (same && same.textContent.trim().replace(/\s+/g, " ").startsWith(needle)) {
        return same;
      }
    }
    for (const block of root.querySelectorAll(BLOCKS)) {
      if (block.textContent.trim().replace(/\s+/g, " ").startsWith(needle)) {
        return block;
      }
    }
    return null;
  }

  /** How far below the top of [block] the anchor's line is, in pixels. */
  function offsetIn(block, anchor) {
    return block.getBoundingClientRect().height * anchor.ratio;
  }

  let curtain = null;

  function addCurtain() {
    if (curtain || cover) {
      return;
    }
    curtain = document.createElement("foundry-curtain");
    const dark = window.matchMedia("(prefers-color-scheme: dark)").matches;
    curtain.style.cssText =
      "position:fixed;inset:0;z-index:2147483646;display:block;background:" + (dark ? "#1d1b20" : "#fff");
    document.documentElement.appendChild(curtain);
    // Never hide a page for long if no answer comes.
    setTimeout(removeCurtain, 8000);
  }

  function removeCurtain() {
    curtain?.remove();
    curtain = null;
  }

  function hide() {
    removeCurtain();
    if (!cover) {
      return;
    }
    // The page opens where the reading view was scrolled to (owner, 2026-12-06).
    const anchor = readerSeen ? lastReaderAnchor : readerAnchor();
    window.visualViewport?.removeEventListener("resize", place);
    window.visualViewport?.removeEventListener("scroll", place);
    clearInterval(refresh);
    refresh = null;
    cover.remove();
    cover = null;
    coverPage = null;
    document.documentElement.style.overflow = savedOverflow;
    readerSeen = false;
    lastReaderAnchor = null;
    if (anchor) {
      goToPageAnchor(anchor);
      // The window may still be growing to full size: put the same line back at the top once it has.
      const again = () => goToPageAnchor(anchor);
      window.addEventListener("resize", again);
      setTimeout(() => window.removeEventListener("resize", again), 1500);
    }
  }

  function goToPageAnchor(anchor) {
    const same = findIn(document.body, anchor);
    if (same) {
      window.scrollTo(0, window.scrollY + same.getBoundingClientRect().top + offsetIn(same, anchor));
      lastPageAnchor = anchor;
      pageSeen = true;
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
      if (wanted) {
        // Until the reading view is ready, a plain backdrop instead of the page flashing by (owner, 2026-12-06).
        if (!cover && article === undefined && !AI_MODE) {
          addCurtain();
        }
        if (canGoLite()) {
          goLite();
        } else if (!lite) {
          whenReady(() => wanted && show());
        }
      } else if (lite) {
        // Opened as a Page: the reading view stays up until the full page replaces it.
        if (!goFull(readerSeen ? lastReaderAnchor : cover ? readerAnchor() : null)) {
          hide();
        }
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
