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
  const SKIP = /(^|\.)(google\.[a-z.]+|claude\.ai|chatgpt\.com|openai\.com|youtube\.com|youtu\.be|vimeo\.com|dailymotion\.com|dai\.ly)$/;
  if (!AI_MODE && (SKIP.test(location.hostname) || location.pathname === "/")) {
    return;
  }

  const APP = "foundryReader";
  /** Tries to reach the app, waiting a little longer each time (about 45 s in all) in case it is still getting ready. */
  // A tab that isn't a window never hears from the app: 6 tries (about 15 s) instead of 9 (45 s) (audit item 6).
  const MAX_TRIES = 6;

  let article; // undefined: not read yet; null: not an article
  let cover = null;
  let savedOverflow = "";
  let tries = 0;

  let port = null;
  let wanted = false;
  /** The reading view's content (its shadow root is closed), for keeping the reading position. */
  let coverPage = null;
  let refresh = null;

  /*
   * Lite mode (owner, 2026-12-06: "render the reader view before the page"). A page that starts loading in a Group view
   * window is stopped straight away: none of its scripts, styles, ads or pictures load. Only its HTML is fetched,
   * Readability reads it, and the reading view shows just the text and the article's own pictures. Opening the window
   * as a Page loads the full page (much of it now from the cache) at the line the reading view was on.
   */
  let lite = false;
  const FULL_KEY = "foundry-full";

  /**
   * How this window shows the page, as the app says (FoundryReader.previewMode): "lite" (above), "cover" (the page
   * loads and a reading view covers it) or "style" (the page loads and is restyled as a reading view; see applyStyle).
   */
  let mode = "lite";

  /** The search this window belongs to (from the app), for opening at the passage that answers it. */
  let query = "";
  /** The sentence Google's answer cites from this page, if it said (from the app). */
  let cited = "";
  /** The opening of the search's AI answer (from the app), once it is in. */
  let answer = "";
  /** Whether the person has touched this page (then its reading view is never moved for them). */
  let touched = false;
  window.addEventListener("touchstart", () => (touched = true), { passive: true, capture: true });
  /** Whether this page's reading view has been taken to its passage already (only the first time it shows). */
  let jumped = false;

  /** What the last lite view asked of the full page: {url, anchor}. Kept in the tab's own session storage. */
  function remembered() {
    try {
      const saved = JSON.parse(sessionStorage.getItem(FULL_KEY) || "null");
      return saved && saved.url === location.href ? saved : null;
    } catch (e) {
      return null;
    }
  }

  /**
   * Loads the full page, at [anchor] if given. [opened]: the window was opened (the next load only is full); otherwise
   * the page isn't an article, and stays full in this tab. Returns false if it can't be remembered (so lite mode won't
   * loop).
   */
  function goFull(anchor, opened) {
    try {
      const saved = { url: location.href, anchor, opened };
      try {
        // The reading view goes along: the full page shows it while it loads, instead of a blank window, and can go
        // back to it later without reading the page again (owner's notes, 2026-12-09). Too big for the tab's storage:
        // the full page just loads.
        sessionStorage.setItem(FULL_KEY, JSON.stringify(opened && article ? { ...saved, article: keepable(article) } : saved));
      } catch (e) {
        sessionStorage.setItem(FULL_KEY, JSON.stringify(saved));
      }
      if (!remembered()) {
        return false;
      }
    } catch (e) {
      return false;
    }
    location.reload();
    return true;
  }

  function keepable(found) {
    return { content: found.content, title: found.title, siteName: found.siteName };
  }

  function canGoLite() {
    if (
      mode !== "lite" ||
      AI_MODE ||
      lite ||
      cover ||
      article !== undefined ||
      document.readyState === "complete" ||
      remembered()
    ) {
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
    // Past the cache straight away: waiting on the stopped page's cache entry cost ~4 s on the emulator. "reload" (not
    // "no-store") still keeps what it downloads, so opening the page takes its HTML from the cache (audit item 13).
    for (const [cache, ms] of [["reload", 12000]]) {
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
    goFull(null, !!found);
  }

  /** The full page opened from a lite view goes to the line the reading view was on. */
  const fromLite = remembered();
  /** The reading view is covering the full page while it loads (opened from a lite view). */
  let handingOff = false;
  if (fromLite && fromLite.opened !== false && fromLite.article) {
    article = fromLite.article;
    handingOff = true;
    // After this script has set everything up (its later constants aren't ready yet at this line).
    queueMicrotask(() => startHandoff(fromLite.anchor));
  } else if (fromLite && fromLite.anchor) {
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
  }
  if (fromLite) {
    try {
      // Opened from a lite view: only this load is full, so the tab goes lite again later (after a restart, say).
      // A page that isn't an article stays full in this tab.
      if (fromLite.opened === false) {
        sessionStorage.setItem(FULL_KEY, JSON.stringify({ url: location.href, anchor: null, opened: false }));
      } else {
        sessionStorage.removeItem(FULL_KEY);
      }
    } catch (e) {}
  }

  /** The longest the reading view waits for a full page that never finishes loading (ads, live streams). */
  const HANDOFF_MAX_MS = 12000;

  /**
   * Opened from a lite view: the same reading view, at the same line, covers the full page while it loads; then the
   * page is scrolled to where the reading view is and the reading view fades away (owner's notes, 2026-12-09).
   */
  function startHandoff(anchor) {
    (function whenRoot() {
      if (!document.documentElement) {
        setTimeout(whenRoot, 10);
        return;
      }
      if (cover || !handingOff) {
        return;
      }
      makeCover(article);
      savedOverflow = document.documentElement.style.overflow;
      document.documentElement.style.overflow = "hidden";
      document.documentElement.appendChild(cover);
      place();
      window.visualViewport?.addEventListener("resize", place);
      window.visualViewport?.addEventListener("scroll", place);
      const same = anchor && findIn(coverPage, anchor);
      if (same) {
        cover.scrollTop = same.getBoundingClientRect().top - cover.getBoundingClientRect().top + offsetIn(same, anchor);
      }
    })();
    window.addEventListener("load", () => setTimeout(finishHandoff, 150), { once: true });
    setTimeout(finishHandoff, HANDOFF_MAX_MS);
  }

  function finishHandoff() {
    if (!handingOff) {
      return;
    }
    handingOff = false;
    if (wanted) {
      // Back in a window meanwhile: it is the reading view there.
      return;
    }
    if (document.body) {
      tagBlocks(document);
    }
    hide(true);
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

  /** Every text on the page that is exactly the query, outside links: the question bubble is one of them. */
  function questionElements(query) {
    const wanted = query.trim().toLowerCase();
    const found = [];
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      // The bubble is the query on its own, not the same word inside the answer's sentences ("A duck is…").
      // Nor a source card titled the same ("How to Fold A Fitted Sheet", a YouTube card under the answer): L0 showed
      // the cards and no answer (owner, 2026-12-19: "the reader mode for ai answer is tripping"). Cards are links.
      if (
        node.data.trim().toLowerCase() === wanted &&
        node.parentElement &&
        !node.parentElement.closest("a[href]") &&
        !besideWords(node.parentElement)
      ) {
        found.push(node.parentElement);
      }
    }
    return found;
  }

  /**
   * Google's AI answer as an article: the part of the conversation that holds the question, without the question,
   * buttons, icons and the "Ask anything" box. Null until the answer has some text.
   */
  function aiAnswer() {
    const query = params.get("q") || "";
    const candidates = query ? questionElements(query) : [];
    if (candidates.length === 0) {
      return null;
    }
    // Climb from the question to the biggest block that still holds only this conversation: stop below the block that
    // also holds the "Ask anything" box or Google's tab links (Images, Videos…). Stopping at the first block with
    // some text kept only the answer's first paragraph (owner, 2026-12-06).
    // Google's tab bar is several udm= links together; a single one can be the answer's own "more images" link.
    // The "Ask anything" box now sits inside the conversation's own block (2026-12-19: stopping below it kept only
    // the question and its time, and a card titled like the query won); the copy drops the box itself.
    // It still stops below the box once the block holds an answer: climbing on to the whole page made the copy so big
    // that tidying it ran past the script time limit and L0 showed Google's page (2026-12-19).
    const outside = el =>
      !!el.querySelector('[role="navigation"]') || el.querySelectorAll('a[href*="udm="]').length >= 3;
    const holdsAnswer = (block, from) => (block.innerText || "").length > from.textContent.length + 200;
    const climb = from => {
      let el = from;
      while (el.parentElement && el.parentElement !== document.body && !outside(el.parentElement)) {
        if (el.parentElement.querySelector('textarea, input[type="text"]') && holdsAnswer(el, from)) {
          break;
        }
        el = el.parentElement;
      }
      return el;
    };
    // A card can carry the query word for word as its title ("How to Fold A Fitted Sheet", a place card "Eiffel
    // Tower"). The question bubble is the one the answer follows: the most text after it, within its block.
    const after = (from, block) => {
      const range = document.createRange();
      range.setStartAfter(from);
      range.setEndAfter(block.lastChild || block);
      return range.toString().length;
    };
    let question = candidates[candidates.length - 1];
    let turn = climb(question);
    let best = -1;
    const seen = [];
    for (const other of candidates) {
      const block = climb(other);
      const following = after(other, block);
      seen.push(`${other.tagName}:${following}`);
      if (following > best) {
        best = following;
        question = other;
        turn = block;
      }
    }
    if (candidates.length > 1 && seen.join() !== aiAnswer.told) {
      aiAnswer.told = seen.join();
      port?.postMessage({ type: "reader-result", reason: `question: ${candidates.length} matches [${seen.join(" ")}]`, ms: 0, url: location.href });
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
    // Each block's words are read once for the whole pass (they were read again for every block below them, and on
    // Google's big pages the pass ran past the script time limit, 2026-12-19); it also gives up after 400 ms.
    plainText.memo = new WeakMap();
    const joinStarted = Date.now();
    for (const block of copy.querySelectorAll("div")) {
      if (Date.now() - joinStarted > 400) {
        break;
      }
      if (besideWords(block) && plainText(block).length < 80) {
        const inline = document.createElement("span");
        inline.append(...block.childNodes);
        block.replaceWith(inline);
        // A block stood on a line of its own: where a word on it now meets a word beside it, a space keeps them apart
        // (2026-12-10, a weather answer: "Clear" and "Feels like 25°" read "ClearFeels like 25°").
        const word = /[\p{L}\p{N}]/u;
        const own = inline.textContent;
        if (word.test((inline.previousSibling?.textContent || "").slice(-1)) && word.test(own.charAt(0))) {
          inline.before(" ");
        }
        if (word.test(own.slice(-1)) && word.test((inline.nextSibling?.textContent || "").charAt(0))) {
          inline.after(" ");
        }
      }
    }
    plainText.memo = null;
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
    // The question goes, with the heading Google wraps it in for screen readers ("AI Mode conversation: …").
    copy.querySelectorAll("[data-foundry-question]").forEach(node => (node.closest('[role="heading"]') || node).remove());
    for (const heading of copy.querySelectorAll('h1, h2, h3, [role="heading"]')) {
      if (/^AI Mode (conversation|reply)\b/i.test(heading.textContent.trim())) {
        heading.remove();
      }
    }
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
    const memo = plainText.memo;
    if (memo?.has(el)) {
      return memo.get(el);
    }
    let text = "";
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (!node.parentElement?.closest("style, script, noscript")) {
        text += node.data;
      }
    }
    text = text.trim();
    memo?.set(el, text);
    return text;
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

  /** Builds the reading view for [found] (not yet on the page); returns the element that holds the article. */
  function makeCover(found) {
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
      .page.answer { padding-top: 34px; }
      [data-foundry-passage] { background: rgba(127, 127, 127, 0.14); border-radius: 8px; padding: 6px 4px; }
      ul, ol { padding-left: 0; list-style-position: inside; }
      pre, table { text-align: left; }
      h1 { text-align: center; font-size: 1.3em; line-height: 1.25; margin: 0.2em 0 0.3em; }
      .site { text-align: center; opacity: 0.65; font-size: 0.8em; margin-bottom: 1.2em; }
      img, video, figure, picture, svg { max-width: 100%; height: auto; display: block; margin: 12px auto; }
      svg[data-foundry-icon] { display: inline-block; width: 1em; height: 1em; margin: 0 0.15em;
                               vertical-align: -0.125em; }
      details > summary { list-style: none; }
      details > summary::-webkit-details-marker { display: none; }
      summary { font-weight: bold; margin: 0.6em 0 0.3em; }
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
    fill(body, found.content);
    title.textContent = found.title || document.title;
    site.textContent = found.siteName || location.hostname.replace(/^www\./, "");
    if (AI_MODE) {
      // L0 is just the answer (owner, 2026-12-12: less on screen): the search is in the search box under it and
      // Google's icon marks whose answer it is. The space on top is for the status pill laid over it.
      page.classList.add("answer");
      page.append(body);
    } else {
      page.append(title, site, body);
    }
    root.append(style, page);
    return body;
  }

  function show() {
    if (cover) {
      return;
    }
    if (!read()) {
      if (AI_MODE) {
        // The answer hasn't arrived yet: look again as soon as the page changes (a fixed 2 s beat cost up to 2 s).
        onPageChange(() => wanted && show());
      } else {
        // Not an article (at least not yet): show the page itself.
        removeCurtain();
      }
      return;
    }
    // Where the page was scrolled to, so the reading view opens at the same place (owner, 2026-12-06).
    const fromPage = pageSeen ? lastPageAnchor : pageAnchor();
    const found = AI_MODE ? read() : article;
    const body = makeCover(found);
    if (AI_MODE) {
      tellAnswer(body);
      reportShown("ai");
      // Follow the answer while it streams in: on each change of the page (at most every 400 ms), until it has held
      // still for a while (it used to be read again every 2 s, for good).
      let shown = body.innerHTML.length;
      const follow = () => {
        const now = aiAnswer();
        if (now && now.content.length !== shown) {
          shown = now.content.length;
          fill(body, now.content);
          tellAnswer(body);
        }
      };
      refresh = followChanges(follow);
    }
    savedOverflow = document.documentElement.style.overflow;
    document.documentElement.style.overflow = "hidden";
    document.documentElement.appendChild(cover);
    removeCurtain();
    if (!AI_MODE) {
      reportShown(lite ? "lite" : "cover");
    }
    place();
    const same = fromPage && findIn(coverPage, fromPage);
    if (same) {
      cover.scrollTop = same.getBoundingClientRect().top - cover.getBoundingClientRect().top + offsetIn(same, fromPage);
    }
    // The reading view now starts where the page was; until it is scrolled, that is its position.
    lastReaderAnchor = fromPage && same ? fromPage : null;
    readerSeen = true;
    if (!AI_MODE && !fromPage && !jumped) {
      jumped = true;
      const passage = bestPassage(coverPage);
      if (passage) {
        markPassage(passage);
        cover.scrollTop += passage.getBoundingClientRect().top - cover.getBoundingClientRect().top - 12;
        lastReaderAnchor = readerAnchor();
      }
    }
    cover.addEventListener("scroll", noteReader, { passive: true });
    window.visualViewport?.addEventListener("resize", place);
    window.visualViewport?.addEventListener("scroll", place);
  }

  /**
   * Puts [html] into [body], its pictures loading only as they come near the window: measured on 2026-12-09, the
   * reading view fetched every picture in the article at once. Parsed in a template first, where nothing loads yet.
   */
  function fill(body, html) {
    const template = document.createElement("template");
    template.innerHTML = html;
    for (const img of template.content.querySelectorAll("img")) {
      img.setAttribute("loading", "lazy");
      img.setAttribute("decoding", "async");
    }
    tidy(template.content);
    body.replaceChildren(template.content);
  }

  /** Calls [action] once, soon after the page next changes. */
  function onPageChange(action) {
    const observer = new MutationObserver(() => {
      observer.disconnect();
      setTimeout(action, 150);
    });
    observer.observe(document.documentElement, { subtree: true, childList: true, characterData: true });
  }

  /**
   * Calls [action] after each change of the page, at most every 400 ms, until the page has held still for 8 s.
   * Returns an id for clearInterval-like stopping (see hide()).
   */
  function followChanges(action) {
    let pending = 0;
    let lastChange = Date.now();
    const observer = new MutationObserver(() => {
      lastChange = Date.now();
      if (!pending) {
        pending = setTimeout(() => {
          pending = 0;
          action();
        }, 400);
      }
    });
    observer.observe(document.documentElement, { subtree: true, childList: true, characterData: true });
    const started = Date.now();
    const idle = setInterval(() => {
      // Still for 8 s, or 3 minutes in all: a page that never stops changing no longer keeps L0 working (audit item 8).
      if (Date.now() - lastChange > 8000 || Date.now() - started > 180000) {
        observer.disconnect();
        clearInterval(idle);
        action();
      }
    }, 2000);
    followers.set(idle, observer);
    return idle;
  }
  const followers = new Map();

  /** L0: the opening of the AI answer goes to the app, for the source windows to find the passages behind it. */
  let toldAnswer = "";
  function tellAnswer(body) {
    // innerText keeps a space between paragraphs and list items ("Breakdown" and "Typical" ran together).
    const text = (body.innerText || body.textContent || "").replace(/\s+/g, " ").trim().slice(0, 500);
    if (text.length < 40 || text === toldAnswer) {
      return;
    }
    toldAnswer = text;
    port?.postMessage({ type: "ai-answer", text });
  }

  /** Tells the app (logcat, tag FoundryReader) how long after the page started its reading view showed. */
  let shownReported = false;
  function reportShown(kind) {
    if (shownReported) {
      return;
    }
    shownReported = true;
    port?.postMessage({
      type: "reader-result",
      reason: kind + " view shown, after the page started,",
      ms: Math.round(performance.now()),
      url: location.href,
    });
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
    // Pages size their icons with their own styles, which a reading view leaves behind: a 14-unit "+" drawn as SVG
    // grew as wide as the window (Lodge's FAQ, 2026-12-12). Icons stay the size of a letter, and the open/close signs
    // of folded questions go: every answer shows (below).
    for (const svg of root.querySelectorAll("svg")) {
      if (svg.parentElement?.closest("svg") || !isIcon(svg)) {
        continue;
      }
      if (svg.closest('summary, button, [role="button"]')) {
        svg.remove();
      } else {
        svg.setAttribute("data-foundry-icon", "");
      }
    }
    // Questions the page folds away (FAQs) show their answers: no tap per question.
    root.querySelectorAll("details").forEach(details => details.setAttribute("open", ""));
    // A list item left empty (its picture or chip removed) would show a bullet on its own.
    for (const item of root.querySelectorAll("li")) {
      if (!item.textContent.trim() && !item.querySelector("img, svg, video, picture, iframe")) {
        item.remove();
      }
    }
  }

  /** An SVG drawn the size of a letter or a button on its page: a small size of its own, or a small drawing. */
  function isIcon(svg) {
    const px = name => {
      const value = svg.getAttribute(name);
      return value && /^\s*[\d.]+(px)?\s*$/.test(value) ? parseFloat(value) : null;
    };
    const width = px("width");
    const height = px("height");
    if (width !== null || height !== null) {
      return Math.max(width || 0, height || 0) <= 64;
    }
    const box = (svg.getAttribute("viewBox") || "").trim().split(/[\s,]+/).map(Number);
    return box.length !== 4 || box.some(isNaN) || Math.max(box[2], box[3]) <= 64;
  }


  /*
   * The passage that answers the search (owner, 2026-12-09: every tap, swipe or scroll between a search and what you
   * wanted counts). Like Google's featured snippets, which open a page at the matching passage, a window's reading view
   * opens at the paragraph that best matches the search, with the search's words in bold: rarer words count for more,
   * and it only moves when that paragraph is further down and clearly better than the opening ones.
   */
  const STOP_WORDS = new Set(
    ("a an the of in on at to for from by with and or not is are was were be been being do does did how what which " +
      "who whom whose why when where can could should would will may might must about into than then there their they " +
      "them this that these those it its as if so vs i me my you your we our also more most very much many some any " +
      "over under around about up down out make makes made known typically usually often generally according " +
      "while during after before between each other such only just than like into onto per via")
      .split(" "),
  );

  function stem(word) {
    let w = word;
    if (w.length > 4 && w.endsWith("ies")) {
      w = w.slice(0, -3) + "y";
    } else if (w.length > 4 && /[sxzh]es$/.test(w)) {
      w = w.slice(0, -2);
    } else if (w.length > 3 && w.endsWith("s") && !w.endsWith("ss")) {
      w = w.slice(0, -1);
    }
    // Gently: "hunting" → "hunt", "recorded" → "record", but "speed" and "during" stay whole.
    if (w.length > 6 && w.endsWith("ing")) {
      w = w.slice(0, -3);
    } else if (w.length > 6 && w.endsWith("ed") && !w.endsWith("eed")) {
      w = w.slice(0, -2);
    }
    return w;
  }

  function wordsOf(text) {
    return (text.toLowerCase().match(/[\p{L}\p{N}]+/gu) || []).filter(w => w.length > 1 && !STOP_WORDS.has(w)).map(stem);
  }

  /** Whether a set of words holds [word]: the same word, or one sharing its first five letters. */
  function holds(words, word) {
    if (words.has(word)) {
      return true;
    }
    if (word.length < 5) {
      return false;
    }
    const start = word.slice(0, 5);
    for (const w of words) {
      if (w.length >= 5 && w.slice(0, 5) === start) {
        return true;
      }
    }
    return false;
  }

  /** The paragraph in [root] that answers the search, if one further down clearly does; null otherwise. */
  function bestPassage(root, keep = () => true) {
    // The sentence the answer cites, if known: the paragraph holding it.
    const flat = text => text.toLowerCase().replace(/\s+/g, " ").trim();
    const start = flat(cited.split(" … ")[0]).slice(0, 40);
    if (start.length >= 12 && root) {
      for (const block of root.querySelectorAll("p, li, dd, blockquote, td, figcaption, h2, h3")) {
        if (keep(block) && flat(block.textContent).includes(start)) {
          port?.postMessage({ type: "reader-result", reason: `passage: cited "${start}"`, ms: 0, url: location.href });
          return block;
        }
      }
    }
    // The answer's opening lines hold its facts; further on it wanders, and every extra word blurs the match.
    const asked = [...new Set(wordsOf(query + " " + cited + " " + answer.slice(0, 260)))];
    if (!asked.length || !root) {
      port?.postMessage({ type: "reader-result", reason: `passage: no search words ("${query}")`, ms: 0, url: location.href });
      return null;
    }
    const blocks = [...root.querySelectorAll("p, li, dd, blockquote, h2, h3, figcaption")].filter(
      b => keep(b) && b.textContent.trim().length > 30 && !b.querySelector("p, li"),
    );
    if (blocks.length < 4) {
      port?.postMessage({ type: "reader-result", reason: `passage: only ${blocks.length} blocks`, ms: 0, url: location.href });
      return null;
    }
    const words = blocks.map(b => new Set(wordsOf(b.textContent)));
    const rarity = new Map(
      asked.map(t => [t, Math.log(1 + blocks.length / (1 + words.filter(w => holds(w, t)).length))]),
    );
    const fromSearch = new Set(wordsOf(query));
    let best = -1;
    let bestScore = 0;
    let openingScore = 0;
    let bestFound = 0;
    let bestNumbers = 0;
    words.forEach((w, i) => {
      let score = 0;
      let found = 0;
      let numbers = 0;
      for (const t of asked) {
        if (holds(w, t)) {
          found++;
          // A number from the answer is the surest sign of the passage that backs it up.
          const isNumber = /\d/.test(t);
          numbers += isNumber ? 1 : 0;
          score += rarity.get(t) * (isNumber ? 2 : fromSearch.has(t) ? 1.2 : 1);
        }
      }
      if (fromSearch.size > 1 && [...fromSearch].every(t => holds(w, t))) {
        score *= 1.5;
      }
      if (i < 3) {
        openingScore = Math.max(openingScore, score);
      }
      if (score > bestScore) {
        bestScore = score;
        best = i;
        bestFound = found;
        bestNumbers = numbers;
      }
    });
    // One stray word ("tear stripes run from the eyes") is not enough: two different words, or a number.
    const jump = best >= 3 && bestScore >= openingScore * 1.3 && (bestFound >= 2 || bestNumbers >= 1);
    port?.postMessage({
      type: "reader-result",
      reason: `passage: [${asked}] in ${blocks.length} blocks, best #${best} ${bestScore.toFixed(1)} vs opening ${openingScore.toFixed(1)}: ${jump ? "jump" : "stay"} "${best >= 0 ? blocks[best].textContent.trim().slice(0, 60) : ""}"`,
      ms: 0,
      url: location.href,
    });
    return jump ? blocks[best] : null;
  }

  /** The AI answer came in after the reading view opened, and nobody has touched it: look again for its passage. */
  function rePick() {
    if (AI_MODE) {
      return;
    }
    const root = cover ? coverPage : document.body;
    const passage = cover ? bestPassage(root) : bestPassage(root, b => !!b.closest("[data-fk]") && b.getClientRects().length > 0);
    const before = root?.querySelector("[data-foundry-passage]");
    if (!passage || passage === before) {
      return;
    }
    before?.removeAttribute("data-foundry-passage");
    markPassage(passage);
    if (cover) {
      cover.scrollTop += passage.getBoundingClientRect().top - cover.getBoundingClientRect().top - 12;
      lastReaderAnchor = readerAnchor();
    } else {
      window.scrollTo(0, window.scrollY + passage.getBoundingClientRect().top - 12);
      styleAnchor = elementAt();
    }
  }

  /** The search's words in [block] in bold, and the block lightly tinted, so the eye lands on it. */
  function markPassage(block) {
    const asked = new Set(wordsOf(query));
    block.setAttribute("data-foundry-passage", "");
    const walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT);
    const texts = [];
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      texts.push(node);
    }
    for (const node of texts) {
      const parts = node.data.split(/([\p{L}\p{N}]+)/u);
      if (!parts.some(part => part && asked.size && holds(asked, stem(part.toLowerCase())))) {
        continue;
      }
      const fragment = document.createDocumentFragment();
      for (const part of parts) {
        if (part && /[\p{L}\p{N}]/u.test(part) && !STOP_WORDS.has(part.toLowerCase()) && holds(asked, stem(part.toLowerCase()))) {
          const strong = document.createElement("b");
          strong.textContent = part;
          fragment.append(strong);
        } else if (part) {
          fragment.append(part);
        }
      }
      node.replaceWith(fragment);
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
  /** The same position as the element itself (style mode: one page, so no matching is needed). */
  let pageElement = null;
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
        if (!cover && !styled && !wanted && FULL_WIDTH()) {
          lastPageAnchor = pageAnchor();
          pageElement = elementAt();
          pageSeen = true;
        } else if (styled && wanted && !FULL_WIDTH()) {
          styleAnchor = elementAt();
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

  /*
   * Style mode (owner, 2026-12-09: "explore the reading view as a stylesheet"): the page loads as usual; Readability
   * reads a copy of it, and the page's own elements that made up the article are marked. A stylesheet then hides
   * everything else and restyles the article like the reading view. Both looks are the same elements, so the reading
   * position carries over exactly, and nothing is built twice.
   */
  let styled = false;
  let styleSheet = null;
  let styleHead = null;
  /** Where the styled page is ({el, ratio}), noted as it scrolls in a window. */
  let styleAnchor = null;

  const STYLE_CSS = `
    :root[data-foundry-style] { --foundry-bg: #fff; --foundry-fg: #1d1b20; --foundry-link: #0b57d0; }
    @media (prefers-color-scheme: dark) {
      :root[data-foundry-style] { --foundry-bg: #1d1b20; --foundry-fg: #e6e0e9; --foundry-link: #a8c7fa; }
    }
    :root[data-foundry-style] { background: var(--foundry-bg) !important; overflow-x: hidden !important;
      overflow-y: auto !important; }
    :root[data-foundry-style] > body { display: block !important; position: static !important;
      box-sizing: border-box !important; width: auto !important; min-width: 0 !important; max-width: none !important;
      height: auto !important; min-height: 0 !important; margin: 0 !important; padding: 14px 12px 48px !important;
      background: var(--foundry-bg) !important; color: var(--foundry-fg) !important; overflow: visible !important;
      transform: none !important; max-width: var(--foundry-width, none) !important; }
    :root[data-foundry-style] > body [data-fh],
    :root[data-foundry-style] > body *:not([data-fk], [data-fp], [data-fk] *) { display: none !important; }
    :root[data-foundry-style] [data-fp="out"] { display: block !important; position: static !important;
      float: none !important; box-sizing: border-box !important; width: auto !important; min-width: 0 !important;
      max-width: none !important; height: auto !important; min-height: 0 !important; max-height: none !important;
      margin: 0 !important; padding: 0 !important; border: 0 !important; background: none !important;
      box-shadow: none !important; transform: none !important; overflow: visible !important; columns: auto !important;
      inset: auto !important; }
    :root[data-foundry-style] [data-fk] { position: static !important; float: none !important;
      box-sizing: border-box !important; max-width: 100% !important; text-align: center !important;
      font-family: Roboto, "Noto Sans", sans-serif !important; overflow-wrap: anywhere !important;
      opacity: 1 !important; visibility: visible !important; transform: none !important; }
    :root[data-foundry-style] :is([data-fk], [data-fk] *) { color: var(--foundry-fg) !important;
      background-color: transparent !important; border-color: transparent !important; box-shadow: none !important; }
    :root[data-foundry-style] [data-fk="top"] { width: auto !important; max-width: 38em !important;
      margin-left: auto !important; margin-right: auto !important; }
    :root[data-foundry-style] [data-fk-show] { display: block !important; }
    :root[data-foundry-style] :is(p, li, dd, dt, blockquote, td, th, div, section)[data-fk] {
      font-size: 15px !important; line-height: 1.55 !important; }
    :root[data-foundry-style] :is(h1[data-fk], foundry-title) { display: block !important; font-size: 20px !important;
      line-height: 1.25 !important; font-weight: bold !important; margin: 0.2em 0 0.3em !important; }
    :root[data-foundry-style] h2[data-fk] { font-size: 18px !important; line-height: 1.3 !important;
      margin: 1em 0 0.4em !important; }
    :root[data-foundry-style] h3[data-fk] { font-size: 16.5px !important; line-height: 1.3 !important;
      margin: 1em 0 0.4em !important; }
    :root[data-foundry-style] :is(h4, h5, h6)[data-fk] { font-size: 15px !important; margin: 1em 0 0.4em !important; }
    :root[data-foundry-style] p[data-fk] { margin: 0 0 1em !important; padding: 0 !important; }
    :root[data-foundry-style] foundry-head { display: block !important; }
    :root[data-foundry-style] foundry-site[data-fk] { display: block !important; font-size: 12px !important;
      opacity: 0.65 !important; margin-bottom: 1.2em !important; }
    :root[data-foundry-style] :is(img, video, picture, figure, iframe)[data-fk],
    :root[data-foundry-style] [data-fk] img { display: block !important; max-width: 100% !important;
      height: auto !important; margin: 12px auto !important; }
    :root[data-foundry-style] figcaption[data-fk] { font-size: 13px !important; opacity: 0.75 !important; }
    :root[data-foundry-style] :is(a[data-fk], [data-fk] a) { color: var(--foundry-link) !important; }
    :root[data-foundry-style] :is(ul, ol)[data-fk] { padding-left: 0 !important; list-style-position: inside !important; }
    :root[data-foundry-style] :is(pre, table)[data-fk] { display: block !important; overflow-x: auto !important;
      text-align: left !important; }
    :root[data-foundry-style] mark[data-fk] { background: none !important; font-weight: bold !important; }
    :root[data-foundry-style] [data-foundry-passage] { background-color: rgba(127, 127, 127, 0.14) !important;
      border-radius: 8px !important; padding: 6px 4px !important; }
  `;

  /**
   * The line at the top of the window: the text node there and the character in it ({el, ratio, node, offset}), so the
   * page opens on that very line. A box (the reading view's title strip, a wrapper, a part the page hides) moved or
   * vanished when the look changed and the page opened far from the line (owner, 2026-12-13: "at the bottom").
   * Null at the very top.
   */
  function elementAt() {
    if (window.scrollY < 20) {
      return null;
    }
    for (const y of [4, 24, 48, 80, 120]) {
      for (const x of [0.5, 0.3, 0.7]) {
        const caret = document.caretPositionFromPoint?.(window.innerWidth * x, y);
        const node = caret?.offsetNode;
        const block = node?.nodeType === Node.TEXT_NODE && node.parentElement?.closest(BLOCKS);
        if (block && !block.closest("foundry-head") && node.data.trim().length >= 10) {
          const rect = block.getBoundingClientRect();
          const ratio = rect.height > 0 ? Math.min(Math.max(-rect.top / rect.height, 0), 1) : 0;
          return { el: block, ratio, node, offset: caret.offset };
        }
      }
    }
    for (const x of [0.5, 0.3, 0.7]) {
      for (const y of [2, 30, 60, 100]) {
        let el = document.elementFromPoint(window.innerWidth * x, y);
        el = el?.closest(BLOCKS) || el;
        if (el && el !== document.body && el !== document.documentElement) {
          const rect = el.getBoundingClientRect();
          if (rect.height > 0) {
            return { el, ratio: Math.min(Math.max(-rect.top / rect.height, 0), 1) };
          }
        }
      }
    }
    return null;
  }

  /**
   * How much of the window's top the page's own bar covers (a header that stays put as the page scrolls, like
   * Reddit's), so the line lands just below it instead of hidden under it.
   */
  function barHeight() {
    for (let el = document.elementFromPoint(window.innerWidth / 2, 2); el && el !== document.body; el = el.parentElement) {
      const position = getComputedStyle(el).position;
      if (position === "fixed" || position === "sticky") {
        const bottom = el.getBoundingClientRect().bottom;
        return bottom > 0 && bottom < window.innerHeight * 0.4 ? bottom : 0;
      }
    }
    return 0;
  }

  /** Scrolls [at]'s element back to the top; if this look hides it, the next element that shows. */
  function goToElement(at) {
    if (!at || !at.el.isConnected) {
      return;
    }
    if (at.node?.isConnected) {
      const range = document.createRange();
      range.setStart(at.node, Math.min(at.offset, at.node.length));
      range.setEnd(at.node, Math.min(at.offset + 1, at.node.length));
      const line = range.getClientRects()[0];
      if (line && line.height > 0) {
        window.scrollTo(0, window.scrollY + line.top - 4 - barHeight());
        return;
      }
    }
    let el = at.el;
    let ratio = at.ratio;
    if (el.getClientRects().length === 0) {
      const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_ELEMENT);
      walker.currentNode = el;
      for (el = walker.nextNode(); el && el.getClientRects().length === 0; el = walker.nextNode()) {}
      ratio = 0;
      if (!el) {
        return;
      }
    }
    const rect = el.getBoundingClientRect();
    window.scrollTo(0, window.scrollY + rect.top + rect.height * ratio);
  }

  function applyStyle() {
    if (styled || !wanted || !document.body || article === null) {
      removeCurtain();
      return;
    }
    if (!marked()) {
      const fromLite = article;
      if (!markArticle(!!fromLite)) {
        if (fromLite) {
          article = fromLite;
          show();
        }
        return;
      }
    }
    const from = pageSeen ? pageElement : elementAt();
    const firstTop = document.body.querySelector('[data-fk="top"]');
    if (firstTop && !styleHead) {
      styleHead = document.createElement("foundry-head");
      const title = document.createElement("foundry-title");
      const site = document.createElement("foundry-site");
      title.textContent = article.title || document.title;
      site.textContent = article.siteName || location.hostname.replace(/^www\./, "");
      styleHead.setAttribute("data-fk", "top");
      title.setAttribute("data-fk", "");
      site.setAttribute("data-fk", "");
      styleHead.append(title, site);
      firstTop.before(styleHead);
    }
    if (!styleSheet) {
      styleSheet = document.createElement("style");
      styleSheet.textContent = STYLE_CSS;
    }
    document.documentElement.append(styleSheet);
    document.documentElement.setAttribute("data-foundry-style", "");
    styled = true;
    fitToWindow();
    window.visualViewport?.addEventListener("resize", fitToWindow);
    // Kept parts the page itself hides (sections it collapses on phones) show, as in the other reading views.
    for (const el of document.body.querySelectorAll(
      ":is(div, section, details, figure, ul, ol, table, p, blockquote)[data-fk]:not([data-fk-show])",
    )) {
      if (getComputedStyle(el).display === "none") {
        el.setAttribute("data-fk-show", "");
      }
    }
    // Questions the page folds away (FAQs) show their answers, as in the other reading views: no tap per question.
    for (const details of document.body.querySelectorAll("details[data-fk]:not([open])")) {
      details.setAttribute("open", "");
    }
    removeCurtain();
    goToElement(from);
    styleAnchor = from;
    // L0 opens at the top of the AI answer: its own source cards hold the very snippets a passage is matched against,
    // and it jumped to them, past the answer (owner, 2026-12-19: "the reader mode for ai answer is tripping").
    if (!AI_MODE && !from && !jumped) {
      jumped = true;
      const passage = bestPassage(document.body, b => !!b.closest("[data-fk]") && b.getClientRects().length > 0);
      if (passage) {
        markPassage(passage);
        window.scrollTo(0, window.scrollY + passage.getBoundingClientRect().top - 12);
        styleAnchor = elementAt();
      }
    }
    reportShown("style");
    const viewport = window.visualViewport;
    port?.postMessage({
      type: "reader-result",
      reason: "style fit: page " + window.innerWidth + " px, window " + Math.round(viewport?.width || 0) + " px, scale " +
        (viewport?.scale || 1).toFixed(2) + ", widest " + document.documentElement.scrollWidth + " px,",
      ms: 0,
      url: location.href,
    });
  }

  /** Whether the page's article elements are marked already (restyling again is then instant). */
  function marked() {
    return !!document.body?.querySelector("[data-fk]");
  }

  /**
   * Reads a copy with Readability and marks the page's elements it kept. False if it isn't (yet) an article; with
   * [once], no second look later (there is a reading view to fall back on).
   */
  function markArticle(once) {
    reads++;
    const startedAt = Date.now();
    let keep = null;
    let found = null;
    let reason = "style";
    try {
      if (isProbablyReaderable(document)) {
        const all = document.body.getElementsByTagName("*");
        for (let i = 0; i < all.length; i++) {
          all[i].setAttribute("data-fs", String(i));
        }
        found = new Readability(document.cloneNode(true)).parse();
        if (found) {
          const copy = new DOMParser().parseFromString(found.content, "text/html");
          keep = new Set(Array.from(copy.querySelectorAll("[data-fs]"), el => el.getAttribute("data-fs")));
        } else {
          reason = "style: Readability found no article";
        }
      } else {
        reason = "style: not an article (isProbablyReaderable)";
      }
    } catch (e) {
      reason = "style error: " + e;
    }
    const final = !!keep || reads >= MAX_READS || once;
    port?.postMessage({
      type: "reader-result",
      reason: final ? reason : reason + ", trying again (" + reads + "/" + MAX_READS + ")",
      ms: Date.now() - startedAt,
      url: location.href,
    });
    if (!keep) {
      if (final) {
        article = null;
        removeCurtain();
      } else {
        const again = () => wanted && applyStyle();
        if (document.readyState !== "complete") {
          window.addEventListener("load", () => setTimeout(again, 500), { once: true });
        } else {
          setTimeout(again, 2000);
        }
      }
      return false;
    }
    article = found;
    for (const el of document.body.querySelectorAll("[data-fs]")) {
      if (keep.has(el.getAttribute("data-fs"))) {
        const parentKept = el.parentElement && keep.has(el.parentElement.getAttribute("data-fs"));
        el.setAttribute("data-fk", parentKept ? "" : "top");
      } else {
        el.setAttribute("data-fh", "");
      }
    }
    // The way down to each kept element stays, without its own look ("out": outside the article).
    for (const el of document.body.querySelectorAll("[data-fk]")) {
      for (let up = el.parentElement; up && up !== document.body; up = up.parentElement) {
        if (up.hasAttribute("data-fk")) {
          continue;
        }
        if (up.hasAttribute("data-fp")) {
          break;
        }
        up.removeAttribute("data-fh");
        up.setAttribute("data-fp", up.closest("[data-fk]") ? "in" : "out");
      }
    }
    return true;
  }

  /**
   * Some pages let their layout grow wider than the window (Wikipedia allows zooming out to a quarter); the article
   * then keeps to what the window shows, as the cover does (place).
   */
  function fitToWindow() {
    const viewport = window.visualViewport;
    if (!styled || !viewport) {
      return;
    }
    const wider = window.innerWidth > viewport.width + 1;
    document.documentElement.style.setProperty("--foundry-width", wider ? viewport.width + "px" : "none");
  }

  function removeStyle() {
    removeCurtain();
    if (!styled) {
      return;
    }
    const at = styleAnchor || elementAt();
    window.visualViewport?.removeEventListener("resize", fitToWindow);
    document.documentElement.style.removeProperty("--foundry-width");
    document.documentElement.removeAttribute("data-foundry-style");
    styleSheet?.remove();
    styleHead?.remove();
    styleHead = null;
    styled = false;
    styleAnchor = null;
    if (at) {
      goToElement(at);
      pageElement = at;
      pageSeen = true;
      holdLine(() => goToElement(at));
    }
  }

  /** How long a just-opened page keeps the reading view's line at the top while it settles. */
  const HOLD_MS = 4000;

  /**
   * Keeps the line at the top while the window grows to full size and the page fills in above it (pictures, players,
   * Reddit's media box pushed the line to the bottom of the screen, 2026-12-13), until the person touches the page.
   * Safari's way: the page under the reading view is the same page, and the line stays put when it shows.
   */
  function holdLine(goBack) {
    let frame = 0;
    const again = () => {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(goBack);
    };
    const grows = new ResizeObserver(again);
    grows.observe(document.documentElement);
    if (document.body) {
      grows.observe(document.body);
    }
    window.addEventListener("resize", again);
    const stop = () => {
      grows.disconnect();
      cancelAnimationFrame(frame);
      window.removeEventListener("resize", again);
      window.removeEventListener("touchstart", stop, true);
      window.removeEventListener("wheel", stop, true);
    };
    window.addEventListener("touchstart", stop, { capture: true, passive: true });
    window.addEventListener("wheel", stop, { capture: true, passive: true });
    setTimeout(stop, HOLD_MS);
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

  function hide(fade) {
    removeCurtain();
    if (!cover) {
      return;
    }
    // The page opens where the reading view was scrolled to (owner, 2026-12-06).
    const anchor = readerSeen ? lastReaderAnchor : readerAnchor();
    window.visualViewport?.removeEventListener("resize", place);
    window.visualViewport?.removeEventListener("scroll", place);
    clearInterval(refresh);
    followers.get(refresh)?.disconnect();
    followers.delete(refresh);
    refresh = null;
    if (fade) {
      const leaving = cover;
      leaving.style.transition = "opacity 180ms ease-out";
      leaving.style.pointerEvents = "none";
      requestAnimationFrame(() => (leaving.style.opacity = "0"));
      setTimeout(() => leaving.remove(), 240);
    } else {
      cover.remove();
    }
    cover = null;
    coverPage = null;
    document.documentElement.style.overflow = savedOverflow;
    readerSeen = false;
    lastReaderAnchor = null;
    if (anchor) {
      goToPageAnchor(anchor);
      holdLine(() => goToPageAnchor(anchor));
    }
  }

  function goToPageAnchor(anchor) {
    const same = findIn(document.body, anchor);
    if (same) {
      window.scrollTo(0, window.scrollY + same.getBoundingClientRect().top + offsetIn(same, anchor));
      lastPageAnchor = anchor;
      pageElement = { el: same, ratio: anchor.ratio };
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
      // tidy.js hides pop-ups only in a window.
      document.documentElement?.toggleAttribute("data-foundry-window", wanted);
      mode = message.mode || "lite";
      query = message.query || query;
      cited = message.passage || cited;
      if (message.answer && message.answer !== answer) {
        answer = message.answer;
        if (jumped && !touched && (cover || styled)) {
          rePick();
        }
      }
      if (handingOff) {
        // The full page is loading under the reading view: it goes once the page has loaded (finishHandoff); back in
        // a window, it simply stays.
        if (wanted) {
          handingOff = false;
        }
        return;
      }
      if ((mode === "page" || mode === "fit") && !AI_MODE) {
        pageMode(wanted);
        return;
      }
      if (wanted) {
        const restyles = mode !== "cover" && !AI_MODE;
        // Until the reading view is ready, a plain backdrop instead of the page flashing by (owner, 2026-12-06).
        if (!cover && !styled && !AI_MODE && (article === undefined || (restyles && !marked()))) {
          addCurtain();
        }
        if (canGoLite()) {
          goLite();
        } else if (restyles && !lite && !cover) {
          // Style mode, and in lite mode a page that has loaded already (opened before, say): the page itself becomes
          // the reading view, so the line carries over exactly both ways (owner, 2026-12-09).
          whenReady(() => wanted && applyStyle());
        } else if (!lite) {
          whenReady(() => wanted && show());
        }
      } else if (lite) {
        // Opened as a Page: the reading view stays up until the full page replaces it.
        if (!goFull(readerSeen ? lastReaderAnchor : cover ? readerAnchor() : null, true)) {
          hide();
        }
      } else if (styled) {
        removeStyle();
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
