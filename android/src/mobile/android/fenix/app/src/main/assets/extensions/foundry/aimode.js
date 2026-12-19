/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

/**
 * Foundry: reads the sources that Google's AI answer (AI Mode, udm=50) cites, in the order they appear, and sends
 * them to the app. The answer streams in, so this checks every couple of seconds and sends again whenever the list
 * grows and has held still for one check.
 */
(function () {
  // Runs as the page starts (document_start), not once it has finished loading: Google's pages in the Group view's
  // windows can keep loading for minutes, and nothing here ran until then (2026-12-09: U0u0 showed plain Google
  // Images, and U1 never reported its top results). The search's first results are fetched from the very start; the
  // rest works on timers, as the page fills in.
  // Run once per page, even if the script is injected twice.
  if (window.foundryAiModeRunning) {
    return;
  }
  window.foundryAiModeRunning = true;
  const params = new URLSearchParams(location.search);
  // Set once Google answers one of this page's fetches with its "unusual traffic" check (a /sorry/ page, or 429): the
  // page then fetches nothing more from Google, so it doesn't add to what set the check off (2026-12-09).
  let googleSaysWait = false;
  // Any Google Images page (U1u0, even if Google dropped our marker on a redirect) gets the compact view; it only
  // shows in small windows, so a full page is unchanged.
  if (params.get("foundry") === "u1" || params.get("udm") === "2") {
    fitResults();
    if (params.get("foundry") === "u1") {
      reportTop("image", topImages);
    }
    return;
  }
  if (params.get("foundry") === "panel") {
    // Opened by the app the moment a search starts, beside the AI answer (2026-12-19: Google's AI Mode takes ~15 s
    // to start answering, and the card waited on it): this page says whether Google has a card (K) and gives the
    // search's first result, in a few seconds.
    const probe = params.get("foundry-probe") === "1";
    isolatePanel(probe);
    if (probe) {
      reportTop("page", topPages);
    }
    return;
  }
  if (params.get("udm") === "14") {
    // U1, Google's plain results: its top page stands in for U2. U0l0, the same search on youtube.com: its top
    // video stands in for U0l1 (owner, 2026-12-09).
    if (/(^|\s)site:youtube\.com\b/i.test(params.get("q") || "")) {
      reportTop("video", topVideos);
    } else {
      reportTop("page", topPages);
    }
    return;
  }
  if (params.get("udm") !== "50") {
    return;
  }
  const query = params.get("q") || "";
  if (firstLoad()) {
    prefetchTops();
  }
  const TICK_MS = 1500;
  const GIVE_UP_MS = 180000;
  /** The answer counts as finished once its list of sources has held still for this many checks. */
  const STILL_TICKS = 4;
  /**
   * An answer that cites nothing counts as finished once the page's words have held still for this many checks, at
   * least [QUIET_MIN_MS] into the search (2026-12-09: "how does a heat pump work" cited no source, and the app said
   * "Reading Google's AI answer…" for the full three minutes).
   */
  const QUIET_TICKS = 6;
  const QUIET_MIN_MS = 15000;
  /** How long to keep looking for late cards after the answer is done. */
  const LATE_WATCH_MS = 60000;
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
        // Some of Google's "/url" links hide the address as a code ("url=CAES…", 2026-12-19, "levitation" on the
        // owner's phone: U2 showed Google's link, not the site): only a real address counts; [realAddress] follows
        // the others.
        const wrapped = [url.searchParams.get("q"), url.searchParams.get("url")].find(v => /^https?:\/\//.test(v || ""));
        return wrapped || null;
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
      // A video site of its own (2026-12-09: "albert einstein" put a Dailymotion video in U1 as a page).
      (host === "dailymotion.com" && path.startsWith("/video/")) ||
      host === "dai.ly" ||
      (host === "tiktok.com" && path.includes("/video/")) ||
      // Instagram reels are clips; a post is a picture (U0u) unless its card says ", video" (owner, 2026-12-06).
      (host === "instagram.com" && /^\/(reels?|tv)\//.test(path)) ||
      (host === "facebook.com" && /^\/(reel|watch|[^/]+\/videos)\b/.test(path))
    ) {
      return "video";
    }
    if (/\.(jpe?g|png|webp|gif|avif)$/i.test(path)) {
      return "image";
    }
    return "page";
  }

  /**
   * What an address really serves, asked of the site itself (headers only). A picture's address need not end in
   * ".jpg": Cornell's bird photos are ".../api/v2/asset/37223828" (owner, 2026-12-08: a photo sat in U2 instead of
   * U0u). Unknown until the answer comes back; the sources are sent again then.
   */
  const servedTypes = new Map();
  function typeOf(href) {
    if (!servedTypes.has(href)) {
      servedTypes.set(href, "pending");
      const controller = new AbortController();
      setTimeout(() => controller.abort(), 5000);
      fetch(href, { method: "HEAD", credentials: "omit", signal: controller.signal })
        .then(response => {
          const type = (response.headers.get("content-type") || "").toLowerCase();
          servedTypes.set(href, type.startsWith("image/") ? "image" : "page");
        })
        .catch(() => servedTypes.set(href, "page"));
    }
    return servedTypes.get(href);
  }

  /** The text a link's "#:~:text=start,end" points at (its start, and its end if any), or "". */
  function citedText(hash) {
    const directive = /:~:text=([^&]+)/.exec(hash || "");
    if (!directive) {
      return "";
    }
    try {
      return directive[1]
        .split(",")
        .filter(part => !part.endsWith("-") && !part.startsWith("-"))
        .map(part => decodeURIComponent(part))
        .join(" … ")
        .slice(0, 300);
    } catch (e) {
      return "";
    }
  }

  function titleOf(anchor) {
    const label = anchor.getAttribute("aria-label") || anchor.textContent || "";
    return label.replace(/\s+/g, " ").trim().slice(0, 140);
  }

  /** Thumbnails and other files the answer's data mentions that are not sources. */
  function isNoise(url) {
    return (
      /(^|\.)(ytimg\.com|ggpht\.com|fbcdn\.net|twimg\.com)$/.test(url.hostname) ||
      url.hostname.startsWith("lookaside.") ||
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
    // The cards at the end of the answer (the swipeable strip) link only through Google's own redirect,
    // "/goto?url=…", which hides the real address. Kept here and followed once (see [resolveGoto]).
    // A card's title is the first plain words in its data (the data starts with an id, then the title).
    let cardTitle = "";
    for (const match of text.matchAll(/"([^"]{6,160})"/g)) {
      const words = match[1];
      if (/\s/.test(words) && !/^https?:|^\/|^[\w-]{20,}$/.test(words)) {
        try {
          cardTitle = JSON.parse('"' + words + '"').replace(/&#39;/g, "'");
        } catch (e) {}
        break;
      }
    }
    for (const match of text.matchAll(/"(\/goto\?url[^"]+)"/g)) {
      try {
        into.push({
          href: location.origin + JSON.parse('"' + match[1] + '"'),
          title: cardTitle,
          via: via + "-card",
          goto: true,
        });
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
    // Plain links in the answer always count too, after Google's data (owner, 2026-12-06: an answer with no
    // citation data showed its video cards as plain links, and none reached U0). Links through Google's redirects
    // are followed like the end cards; Google's own pages are dropped later.
    const links = [];
    const bubble = questionBubble();
    for (const anchor of document.querySelectorAll("a[href]")) {
      if (!inAnswer(anchor, bubble)) {
        continue;
      }
      const raw = anchor.getAttribute("href") || "";
      const viaGoogle = raw.startsWith("/goto") || (raw.startsWith("/url") && !/[?&]q=https?/.test(raw));
      links.push({
        href: viaGoogle ? location.origin + raw : raw,
        title: titleOf(anchor),
        via: "link",
        goto: viaGoogle,
        video: /,\s*video\b/i.test(anchor.getAttribute("aria-label") || ""),
      });
    }
    // Only what the answer cites: its data, its cards and its links (owner, 2026-12-06: nothing forced by a scan).
    return citations.concat(list, labelledCards(), links);
  }



  /**
   * U1u0, Google Images, as a reading view in small windows (owner, 2026-12-06: Chrome's reader mode handles Google
   * Images, so should we): the result pictures in a centred two-column grid under the query, on the reader's dark
   * background. It covers the page only while the window is small; the full page is Google's own.
   */
  function fitResults() {
    let cover = null;
    let grid = null;
    const seen = new Set();
    /** Each picture in the reading view, by the result it came from, to keep the place when switching views. */
    const sourceOf = new Map();

    function build() {
      cover = document.createElement("foundry-images");
      const root = cover.attachShadow({ mode: "closed" });
      const style = document.createElement("style");
      style.textContent = `
        /* One picture at a time, snapping like a feed (owner, 2026-12-06), never larger than the picture itself. */
        :host { all: initial; position: fixed; inset: 0; z-index: 2147483647; display: block;
                background: #1c1b22; color: #fbfbfe; overflow-y: auto; font: 16px/1.4 sans-serif;
                scroll-snap-type: y mandatory; }
        @media (min-height: 561px) { :host { display: none; } }
        header { scroll-snap-align: start; padding: 10px 12px 6px; text-align: center; }
        h1 { font-size: 18px; margin: 0; }
        .site { color: #9e9ea6; font-size: 12px; }
        figure { box-sizing: border-box; height: 100vh; margin: 0; padding: 10px 12px; scroll-snap-align: start;
                 display: flex; flex-direction: column; align-items: center; justify-content: center; }
        img { display: block; width: auto; height: auto; max-width: 100%; max-height: calc(100% - 24px);
              object-fit: contain; border-radius: 10px; background: #2b2a33;
              opacity: 0; transition: opacity 250ms ease-out; }
        img.ready { opacity: 1; }
        figcaption { max-width: 100%; font-size: 12px; color: #b8b8c2; margin-top: 6px; overflow: hidden;
                     text-overflow: ellipsis; white-space: nowrap; }
      `;
      const title = document.createElement("h1");
      title.textContent = params.get("q") || "";
      const site = document.createElement("div");
      site.className = "site";
      site.textContent = "Google Images";
      const header = document.createElement("header");
      header.append(title, site);
      grid = document.createElement("div");
      root.append(style, header, grid);
      document.documentElement.append(cover);
    }

    /** Adds result pictures that have loaded since the last look (the page fills in as it scrolls and loads). */
    function fill() {
      if (!document.body) {
        return;
      }
      for (const img of document.images) {
        const src = img.currentSrc || img.src;
        // Results are big on screen; the chips above them ("Cute", "Drawing") and logos are small.
        if (!src || seen.has(src) || img.clientWidth < 60 || img.clientHeight < 45 || img.naturalWidth < 60) {
          continue;
        }
        if (img.closest('header, [role="banner"], [role="navigation"]')) {
          continue;
        }
        seen.add(src);
        if (!cover) {
          build();
        }
        const figure = document.createElement("figure");
        const picture = document.createElement("img");
        // Never shown larger than it is: a small picture sits in the middle rather than being stretched.
        picture.style.maxWidth = "min(100%, " + img.naturalWidth + "px)";
        picture.style.maxHeight = "min(calc(100% - 24px), " + img.naturalHeight + "px)";
        picture.alt = img.alt || "";
        picture.addEventListener("load", () => picture.classList.add("ready"), { once: true });
        picture.src = src;
        const caption = document.createElement("figcaption");
        caption.textContent = img.alt || "";
        figure.append(picture, caption);
        grid.append(figure);
        sourceOf.set(figure, img);
      }
    }

    // Keep the place between the reading view and the full page (owner, 2026-12-06): opening the page lands on the
    // picture last looked at, and coming back to the window shows the result the page was at.
    let small = window.innerHeight <= 560;
    window.addEventListener("resize", () => {
      const nowSmall = window.innerHeight <= 560;
      if (!cover || nowSmall === small) {
        small = nowSmall;
        return;
      }
      small = nowSmall;
      const figures = [...sourceOf.keys()];
      if (!nowSmall) {
        const top = cover.getBoundingClientRect().top;
        const first = figures.find(figure => figure.getBoundingClientRect().bottom > top + 20);
        if (first && cover.scrollTop > 20) {
          sourceOf.get(first).scrollIntoView({ block: "start" });
        }
      } else {
        const first = figures.find(figure => sourceOf.get(figure).getBoundingClientRect().bottom > 20);
        if (first && window.scrollY > 20) {
          cover.style.scrollBehavior = "auto";
          cover.scrollTop = first.offsetTop - 8;
        }
      }
    });

    // Results arrive late on a phone: keep looking for 25 s as the page fills in.
    for (const delay of [500, 1500, 3000, 5000, 8000, 12000, 18000, 25000]) {
      setTimeout(fill, delay);
    }
  }


  /**
   * The search's own first results, straight away (owner, 2026-12-09: "don't wait for the page to load, just look at
   * its first result"). From the AI answer's page, which loads first, the three result pages are fetched in the
   * background and only read, never shown: Google's results (U1's fallback), Google on youtube.com (U0l1's) and Google
   * Images of flickr.com photos (U0u1's). Their own windows still report too, in case these fail.
   */
  /**
   * Whether this page is loading for the first time in its tab: not reloaded, and not brought back with its tab after
   * a restart (that is a history load). The search's first results are read once (2026-12-10: reopening a group after
   * a restart reloaded its AI page, and the reload read Google's three result pages again: three more requests to
   * Google, for results the group already had).
   */
  function firstLoad() {
    try {
      const entry = performance.getEntriesByType("navigation")[0];
      if (entry && entry.type) {
        return entry.type === "navigate";
      }
      return performance.navigation.type === 0;
    } catch (e) {
      return true;
    }
  }

  /**
   * For testing on the Mac: saves [doc] as read into the app's files (files/foundry-debug/), if the app's files hold
   * `foundry-debug-pages`; nothing otherwise. The app is asked once per page.
   */
  async function savePage(name, doc) {
    try {
      if (savePage.wanted === undefined) {
        savePage.wanted = browser.runtime.sendNativeMessage("foundry", { type: "debug-pages-wanted" });
      }
      if ((await savePage.wanted) === true) {
        const html = typeof doc === "string" ? doc : "<!DOCTYPE html>" + doc.documentElement.outerHTML;
        browser.runtime.sendNativeMessage("foundry", { type: "debug-page", name, html });
      }
    } catch (e) {}
  }

  function prefetchTops() {
    const q = params.get("q") || "";
    // Each kind tries its readers in turn until one finds a result. A reader with [raw] scans the page's source as it
    // downloads, without building the page (owner, 2026-12-10: U0x1 is "found through crawlers on page source itself
    // rather than having to load the whole U0x0 webpages"); the others build the page from what has come so far.
    const look = async (kind, readers) => {
      let sources = [];
      const notes = [];
      let lastDoc = null;
      for (const reader of readers) {
        try {
          const read = reader.raw
            ? await readRawUntil(reader.address, reader.find())
            : await readUntilFound(reader.address, reader.find);
          sources = read.sources;
          lastDoc = read.doc || null;
          notes.push(`${reader.name}: ${Math.round(read.bytes / 1024)} KB read`);
          // ("page" is saved when its answer is looked for.)
          if (kind !== "page") {
            savePage(`${q} ${kind} ${reader.name}`, read.doc || read.text);
          }
          if (sources.length) {
            break;
          }
        } catch (e) {
          notes.push(`${reader.name}: ${e}`);
        }
      }
      browser.runtime.sendNativeMessage("foundry", {
        type: "top-results",
        kind,
        query: q,
        sources,
        // Not "fetched ahead" when Google asked to wait: the app then doesn't load the stand-in window instead.
        debug:
          (sources.length
            ? "fetched ahead (" + notes.join("; ") + ")"
            : googleSaysWait
              ? "not fetched: Google asks to check for unusual traffic"
              : "fetched ahead, none found (" + notes.join("; ") + ")" + (lastDoc ? describe(lastDoc) : "")) +
          (kind === "page" ? topOutline : ""),
      });
    };
    // Once Google won't say where its result links go (followGoto.refused), reading on can't find one: stop, and the
    // next reader (or the app) takes over.
    const orGiveUp = find => async doc => {
      const found = await find(doc);
      if (!found.length && followGoto.refused) {
        throw new Error("Google wouldn't say where its results go (" + (followGoto.last || "") + ")");
      }
      return found;
    };
    // One read of Google's "All" results gives both its own answer, if it has one (an isolated view of it becomes U1,
    // owner 2026-12-09), and its first web result (U1's fallback): one request to Google where it was two.
    let answerLooked = false;
    let topOutline = "";
    const google = "https://www.google.com/search?";
    // The first result and Google's own card come from the card page the app opens beside this one (isolatePanel's
    // probe), which loads in seconds; this page's own read of Google's results waited on the AI answer (2026-12-19).
    // Videos: Google's results on youtube.com (U0l0), real videos first (videoFirst). YouTube's own results page
    // can't be read this way: it answers a page's background request with "No results found" (2026-12-10).
    look("video", [
      { name: "google", address: google + "udm=14&q=" + encodeURIComponent(q + " site:youtube.com"), find: orGiveUp(topVideos) },
    ]);
    // Pictures: Google Images' photos on flickr.com (U0u0), read from the source; the full pictures' addresses sit in
    // its data, about 600 KB in. Photos from anywhere when Flickr has none (2026-12-10: "holika dahan 2027 date").
    look("image", [
      {
        name: "flickr",
        raw: true,
        address: google + "udm=2&tbs=itp:photo&q=" + encodeURIComponent(q + " site:flickr.com"),
        find: rawImageFinder,
      },
      { name: "photos", raw: true, address: google + "udm=2&tbs=itp:photo&q=" + encodeURIComponent(q), find: rawImageFinder },
    ]);
  }

  /**
   * Reads a page's source as it downloads and stops as soon as [find] finds results in the text so far: a crawler on
   * the source, which never builds the page, so it can look at every piece as it comes (building the page every 48 KB
   * cost the answer page's own thread on a phone). A Google page, fetched as the page this runs on would. [find] may
   * build the page itself at the end ([done]) as a last way in.
   */
  async function readRawUntil(address, find) {
    if (googleSaysWait) {
      throw new Error("Google asked to check for unusual traffic");
    }
    const response = await withTimeout(fetchAsPage(address), 20000);
    checkNotBlocked(response);
    if (!response.ok) {
      throw new Error(`${response.status} from ${new URL(address).hostname}`);
    }
    let reader = null;
    try {
      reader = response.body.getReader();
    } catch (e) {
      // No stream to read: the whole page, then.
    }
    if (!reader) {
      const text = await withTimeout(response.text(), 20000);
      return { sources: await find(text, true), text, bytes: text.length };
    }
    const decoder = new TextDecoder();
    let text = "";
    const stop = setTimeout(() => reader.cancel().catch(() => {}), 20000);
    try {
      for (;;) {
        const chunk = await reader.read();
        const value = chunk.value ?? chunk.wrappedJSObject?.value;
        if (value) {
          text += decoder.decode(value, { stream: true });
        }
        const sources = await find(text, chunk.done);
        if (sources.length || chunk.done) {
          // Found: the rest of the page isn't downloaded.
          reader.cancel().catch(() => {});
          return { sources, text, bytes: text.length };
        }
      }
    } catch (e) {
      reader.cancel().catch(() => {});
      throw e;
    } finally {
      clearTimeout(stop);
    }
  }

  /**
   * Google Images' first full-size picture, from its page's source as it downloads: Google keeps each result's
   * picture in the page's data as ["https://…", height, width]. Each call scans only what is new (with an overlap for
   * an entry split between pieces). At the end, with none found that way, the page is built once and read as before.
   */
  function rawImageFinder() {
    let from = 0;
    return async (text, done) => {
      const entry = /\["(https?:\/\/[^"]{10,500}?)",(\d{2,5}),(\d{2,5})\]/g;
      entry.lastIndex = Math.max(0, from - 1200);
      from = text.length;
      for (let match = entry.exec(text); match; match = entry.exec(text)) {
        let url;
        try {
          url = new URL(JSON.parse('"' + match[1] + '"'));
        } catch (e) {
          continue;
        }
        if (goodPicture(url, Number(match[2]), Number(match[3]))) {
          return [{ url: url.href, title: "" }];
        }
      }
      return done ? topImages(new DOMParser().parseFromString(text, "text/html")) : [];
    };
  }

  /**
   * Whether a picture from Google Images' data can stand for the search: not Google's own, big enough, not a Flickr
   * member's profile picture (2026-12-09: a stranger's face for "100 eur to inr"), nor a link only Google's crawler is
   * shown the picture at (lookaside.instagram.com, lookaside.fbsbx.com: a browser gets the post's login page).
   */
  function goodPicture(url, height, width) {
    return (
      !isGoogleHost(url.hostname) &&
      !url.hostname.startsWith("lookaside.") &&
      height >= 200 &&
      width >= 200 &&
      !url.pathname.includes("/buddyicons/")
    );
  }

  /**
   * Fetches a results page and reads it as it arrives, stopping the download as soon as [find] finds results in what
   * has come so far (owner, 2026-12-09: look at the first result without downloading the whole page). Returns the
   * results, the page as read, and how much was read.
   */
  async function readUntilFound(address, find) {
    if (googleSaysWait) {
      throw new Error("Google asked to check for unusual traffic");
    }
    const response = await withTimeout(fetchAsPage(address), 20000);
    checkNotBlocked(response);
    let reader = null;
    try {
      reader = response.body.getReader();
    } catch (e) {
      // No stream to read: the whole page, then.
    }
    if (!reader) {
      const html = await withTimeout(response.text(), 20000);
      const doc = new DOMParser().parseFromString(html, "text/html");
      return { sources: await find(doc), doc, bytes: html.length };
    }
    const decoder = new TextDecoder();
    let html = "";
    let looked = 0;
    const stop = setTimeout(() => reader.cancel().catch(() => {}), 20000);
    try {
      for (;;) {
        const chunk = await reader.read();
        const done = chunk.done;
        // The page's own fetch hands back the page's objects: their fields may need unwrapping (Xrays).
        const value = chunk.value ?? chunk.wrappedJSObject?.value;
        if (value) {
          html += decoder.decode(value, { stream: true });
        }
        // Parsing is the costly part: look again every 48 KB once result links have started to arrive (before any,
        // there is nothing to find), and at the end.
        const links = /\/goto\?url=|\/url\?(q|sa)=/.test(html);
        if (done || (links && html.length - looked > 49152)) {
          looked = html.length;
          const doc = new DOMParser().parseFromString(html, "text/html");
          const sources = await find(doc);
          if (sources.length || done) {
            // Found: the rest of the page isn't downloaded.
            reader.cancel().catch(() => {});
            return { sources, doc, bytes: html.length };
          }
        }
      }
    } catch (e) {
      // Given up: the rest of the page isn't downloaded either.
      reader.cancel().catch(() => {});
      throw e;
    } finally {
      clearTimeout(stop);
    }
  }

  /**
   * Fetches a Google page as the Google page this runs on would itself: a same-site request with its cookies and its
   * address as the referrer, like Google's own scripts make, rather than an add-on's bare request (2026-12-09: after a
   * day of tests Google answered the add-on's requests with its "unusual traffic" check). The add-on's own fetch if
   * the page's can't be used.
   */
  async function fetchAsPage(address) {
    if (typeof content !== "undefined" && typeof content.fetch === "function") {
      try {
        return await content.fetch(address);
      } catch (e) {
        // The add-on's own fetch, below.
      }
    }
    return fetch(address, { credentials: "include", headers: { Accept: "text/html" } });
  }

  /** [promise], or a failure after [ms]. */
  function withTimeout(promise, ms) {
    let timer;
    return Promise.race([
      promise,
      new Promise((resolve, reject) => {
        timer = setTimeout(() => reject(new Error(`no answer in ${ms / 1000} s`)), ms);
      }),
    ]).finally(() => clearTimeout(timer));
  }

  /** The results list of a Google "All" page. */
  function resultsList(doc) {
    return doc.querySelector("#rso") || doc.querySelector('[role="main"]');
  }

  /**
   * The page's first web result: a link with a heading going out through Google's redirect or to another site, and
   * not in one of Google's own strips (2026-12-09: "15% of 240" opened with a strip of YouTube Shorts).
   */
  /**
   * Google's first web result as Google shows it: {title, site, snippet, thumb}; thumb is the small picture Google
   * inlines next to it (a data: address), or "". Null without a title.
   */
  function topCard(doc) {
    const link = firstWebResult(doc);
    const heading = link?.querySelector('h3, [role="heading"]');
    if (!heading) {
      return null;
    }
    // The result's box: the biggest block around the link that is still just this result.
    let box = link;
    while (box.parentElement && box.parentElement !== doc.body && visibleText(box.parentElement).length < 700) {
      box = box.parentElement;
    }
    const title = heading.textContent.trim();
    const site = visibleText(link).replace(title, "").trim().split(/\s*[›·]\s*|\s+https?:\/\//)[0].slice(0, 60);
    const all = visibleText(box).replace(/\s+/g, " ");
    const after = all.slice(all.indexOf(title) + title.length);
    const snippet = after
      .replace(visibleText(link).replace(title, "").replace(/\s+/g, " ").trim(), "")
      .replace(/^\s*Web results\s*/, "")
      .trim()
      .slice(0, 320);
    const thumb =
      [...box.querySelectorAll("img")]
        .map(i => i.getAttribute("src") || "")
        .find(src => /^data:image\/(jpeg|png|webp)/.test(src) && src.length > 2000 && src.length < 80000) || "";
    // The address Google shows under the title, so the app can tell the card belongs to the window's result.
    const host = (/https?:\/\/([^\s›/]+)/.exec(visibleText(link)) || [])[1] || "";
    return { title, site, snippet, thumb, host: host.replace(/^www\./, "") };
  }

  function firstWebResult(doc) {
    return [...doc.querySelectorAll("a[href]")].find(
      a =>
        a.querySelector('h3, [role="heading"]') &&
        /^\/goto\?|^\/url\?|^https?:\/\/(?!(www\.)?google\.)/.test(a.getAttribute("href") || "") &&
        !inGoogleStrip(a, doc),
    );
  }

  /**
   * Whether [anchor] sits in one of Google's own strips on its "All" page (Short videos, Images, People also ask,
   * Top stories, ads…) rather than in a web result of its own. Their links are no page's first result: U-1, Google's
   * plain web results, has none of them.
   */
  function inGoogleStrip(anchor, doc) {
    const list = resultsList(doc);
    if (!list || !list.contains(anchor)) {
      return false;
    }
    let block = anchor;
    while (block.parentElement && block.parentElement !== list) {
      block = block.parentElement;
    }
    return notAnAnswer(visibleText(block));
  }

  /**
   * Whether a block at the top of Google's "All" results, by its words, isn't an answer of Google's own: the AI's (L0
   * has the AI answer), pictures and videos (U0 has them), more questions and searches, word games, ads, results in
   * another language ("Results in Gujarati"). Seen 2026-12-09 on 15 searches. (A function, not a constant: U1's
   * answer page stops this script before its later constants are set.)
   */
  function notAnAnswer(text) {
    // A strip can open with a "Live" badge and when it was updated (2026-12-10: "Live Updated 3:35 am What people are
    // saying…", a sports search).
    // On the live page (the card page opened with the search, 2026-12-19) a strip can also open with its hidden
    // feedback label: "Choose what you’re giving feedback on Short videos…".
    const heading = text
      .replace(/^Choose what you(['’]| a)re giving feedback on\s*/i, "")
      .replace(/^(•\s*)?Live\s+(Updated\s+[\d:.]+\s*([ap]\.?m\.?)?\s*)?/i, "");
    return /^(•\s*)?(An AI Overview|AI Overview|AI Mode|Thinking|People also|Things to know|You may also|Related searches|Images|Short videos|Videos|Top stories|News|Discussions|Perspectives|What people are saying|Word Coach|Sponsored|Ads\b|Results in\b)/i.test(
      heading,
    );
  }

  /**
   * Google's own answer at the top of its "All" results (a calculator, a dictionary entry, the weather, a person's
   * facts…): the results list's blocks before its first web result, without the ones that aren't (notAnAnswer),
   * scripts or empty spacers. Null when there is none.
   */
  function answerBlocks(doc) {
    const list = resultsList(doc);
    const first = firstWebResult(doc);
    if (!list || !first || !list.contains(first)) {
      return null;
    }
    // Everything in the list before the first web result, block by block: the elements before it at each level up to
    // the list, in page order (2026-12-10: a sports card sat inside the same block of the list as the first result).
    const before = [];
    for (let el = first; el && el !== list; el = el.parentElement) {
      const level = [];
      for (let prev = el.previousElementSibling; prev; prev = prev.previousElementSibling) {
        level.unshift(prev);
      }
      before.unshift(...level);
    }
    const blocks = [];
    for (const el of before) {
      const text = visibleText(el);
      if (text.split(" ").length < 3 || /^\(function\(|^window\.|^var /.test(text)) {
        continue;
      }
      if (notAnAnswer(text)) {
        continue;
      }
      blocks.push(el);
    }
    // A heading alone (a name and what it is: "Marie Curie Polish-French physicist and chemist") isn't an answer; a
    // clock ("10:19 PM Wednesday, 9 December 2026 (GMT+9) Tokyo, Japan") or a short sum with a number is.
    const words = blocks.map(visibleText).join(" ").split(" ").length;
    return words >= 8 || (words >= 5 && /\d/.test(blocks.map(visibleText).join(" "))) ? blocks : null;
  }

  /**
   * For the log: what Google's "All" page has above its first web result, block by block (the elements before it at
   * each level up, in page order), so a missed answer box can be told from the log, without another search
   * (2026-12-10: a sports search had none). "+" would count as an answer, "-" is one of Google's strips (notAnAnswer),
   * "^" sits outside the results list (answerBlocks never looks there).
   */
  function outlineTop(doc) {
    const first = firstWebResult(doc);
    const list = resultsList(doc);
    if (!first || !list) {
      return " | top: no " + (list ? "web result" : "results list");
    }
    const lines = [];
    for (let el = first; el && el !== doc.body; el = el.parentElement) {
      for (let prev = el.previousElementSibling; prev; prev = prev.previousElementSibling) {
        if (prev.matches('script, style, noscript, header, nav, footer, form, [role="navigation"], [role="banner"]')) {
          continue;
        }
        const text = visibleText(prev);
        if (text.split(" ").length < 3 || /^\(function\(|^window\.|^var /.test(text)) {
          continue;
        }
        const where = list.contains(prev) ? "" : "^";
        const name = prev.tagName.toLowerCase() + (prev.id ? "#" + prev.id : "");
        lines.unshift(`${where}${notAnAnswer(text) ? "-" : "+"}${name} ${text.slice(0, 60)}`);
      }
    }
    return (" | top: " + (lines.join(" / ") || "nothing") + " | first: " + visibleText(first).slice(0, 60)).slice(0, 1500);
  }

  /** An element's words as they show: without the text of its style sheets and scripts. */
  function visibleText(el) {
    const parts = [];
    const walker = (el.ownerDocument || document).createTreeWalker(el, NodeFilter.SHOW_TEXT, {
      acceptNode: node => (node.parentElement?.closest("style, script, noscript") ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT),
    });
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      parts.push(node.data);
    }
    return parts.join(" ").replace(/\s+/g, " ").trim();
  }

  /**
   * A still copy of Google's own answer, made from the "All" page as fetched: a page of its own with the answer's
   * blocks and the elements around them, Google's style sheets and none of its scripts, so it looks as on Google's
   * page. U1 shows it the moment the answer is found, instead of a blank window while Google's page loads (owner,
   * 2026-12-09: minimise the wait between the search and the knowledge); the live page loads when U1 is opened (a tap
   * in the Group view opens, it never reaches the page). "" if it can't be made.
   */
  function answerSnapshot(doc) {
    try {
      const copy = doc.cloneNode(true);
      // What a page shows only without scripts: read with scripts off, its "hide everything" style sheet
      // (table,div,span,p{display:none}) counts too, and blanked the copy (2026-12-09).
      for (const el of copy.querySelectorAll("noscript")) {
        el.remove();
      }
      const blocks = answerBlocks(copy);
      if (!blocks || !copy.head || !copy.body) {
        return "";
      }
      // Parts Google fills in by script after the page loads (2026-12-10: a football club's matches): the copy would
      // only say so, and the live page shows them.
      if (blocks.some(block => /This is taking longer than usual/i.test(visibleText(block)))) {
        return "";
      }
      // Google's style sheets sit all over its page, often beside other parts (2026-12-09: a dictionary entry lost its
      // look): keep every one, in page order, in the head.
      for (const sheet of [...copy.body.querySelectorAll("style")]) {
        if (!blocks.some(block => block.contains(sheet))) {
          copy.head.append(sheet);
        }
      }
      const path = new Set();
      for (const block of blocks) {
        for (let el = block.parentElement; el; el = el.parentElement) {
          path.add(el);
        }
      }
      // Keep the answer's blocks whole and the elements on the way down to them.
      const prune = el => {
        for (const child of [...el.children]) {
          if (blocks.includes(child)) {
            continue;
          }
          if (path.has(child)) {
            prune(child);
          } else {
            child.remove();
          }
        }
      };
      prune(copy.body);
      // Pictures Google fills in by script (a 1-pixel stand-in until then, 2026-12-09: Marie Curie's photo was a
      // blank box): the pictures the page's scripts hold for them, where the copy was made late enough to have them.
      const pictures = new Map();
      for (const script of doc.querySelectorAll("script")) {
        const text = script.textContent;
        for (const match of text.matchAll(/var s='(data:image\/[^']+)';var ii=\[([^\]]*)\]/g)) {
          const src = match[1].replace(/\\x3d/g, "=").replace(/\\\//g, "/");
          for (const id of match[2].matchAll(/'([^']+)'/g)) {
            pictures.set(id[1], src);
          }
        }
        for (const match of text.matchAll(/google\.(?:ldi|pim)\s*=\s*(\{[^}]*\})/g)) {
          try {
            for (const [id, src] of Object.entries(JSON.parse(match[1].replace(/\\x3d/g, "=").replace(/\\x26/g, "&")))) {
              if (typeof src === "string" && !pictures.has(id)) {
                pictures.set(id, src);
              }
            }
          } catch (e) {}
        }
      }
      for (const img of copy.querySelectorAll("img[id]")) {
        if (pictures.has(img.id)) {
          img.setAttribute("src", pictures.get(img.id));
        }
      }
      for (const el of copy.querySelectorAll('script, iframe, link:not([rel~="stylesheet"])')) {
        el.remove();
      }
      // Only the style rules the copy uses: Google's page carries about 230 KB of them, and the copy becomes the
      // window tab's address, which the browser saves with its tabs.
      for (const sheet of copy.querySelectorAll("style")) {
        sheet.textContent = usedRules(sheet.textContent, copy);
      }
      // Pictures Google fills in by script: the address it gave, if any.
      for (const img of copy.querySelectorAll("img[data-src]:not([src])")) {
        img.setAttribute("src", img.getAttribute("data-src"));
      }
      const charset = copy.createElement("meta");
      charset.setAttribute("charset", "utf-8");
      const base = copy.createElement("base");
      base.setAttribute("href", "https://www.google.com/");
      // In the middle of the window (owner, 2026-12-10: "centring the knowledge panel along the vertical and horizontal
      // of U1", a clock sat in the window's top corner): down the middle when it is shorter than the window, and a
      // short answer's words (a clock, a sum) across the middle too; a big box keeps its own layout.
      const short = blocks.map(visibleText).join(" ").split(" ").length <= 30;
      const style = copy.createElement("style");
      style.textContent =
        "html { height: 100% !important; }" +
        " body { padding: 8px 0 24px !important; min-height: 100% !important; box-sizing: border-box !important;" +
        " display: flex !important; flex-direction: column !important; justify-content: center !important;" +
        (short ? " text-align: center !important;" : "") +
        " }";
      // Laid out as on a narrow phone (320 px, the least Google's boxes are made for) and shrunk to fit the window:
      // at the window's own width (about 180 px) they cut what matters (2026-12-10: a match's date, place names, the
      // share price's "today"). The text is smaller, but all of it is there.
      for (const meta of copy.querySelectorAll('meta[name="viewport"]')) {
        meta.remove();
      }
      const viewport = copy.createElement("meta");
      viewport.setAttribute("name", "viewport");
      viewport.setAttribute("content", "width=320");
      copy.head.prepend(charset, viewport, base);
      copy.head.append(style);
      return "<!DOCTYPE html>" + copy.documentElement.outerHTML;
    } catch (e) {
      return "";
    }
  }

  /**
   * The rules of style sheet [css] that style something in [doc]: each rule's selectors are asked of [doc] (without
   * states like ":hover", which a still page can't be in); rules inside @media and @supports likewise, other at-rules
   * (fonts, animations) kept whole. A selector [doc] can't read is kept.
   */
  function usedRules(css, doc) {
    let out = "";
    let at = 0;
    while (at < css.length) {
      const open = css.indexOf("{", at);
      if (open < 0) {
        break;
      }
      let depth = 1;
      let end = open + 1;
      for (; end < css.length && depth; end++) {
        if (css[end] === "{") {
          depth++;
        } else if (css[end] === "}") {
          depth--;
        }
      }
      const head = css.slice(at, open).trim();
      const body = css.slice(open + 1, end - 1);
      if (/^@(media|supports)\b/i.test(head)) {
        const inner = usedRules(body, doc);
        if (inner) {
          out += head + "{" + inner + "}";
        }
      } else if (head.startsWith("@") || stylesSomething(head, doc)) {
        out += head + "{" + body + "}";
      }
      at = end;
    }
    return out;
  }

  function stylesSomething(selectors, doc) {
    for (const selector of selectors.split(",")) {
      const plain = selector.replace(/::?[\w-]+(\([^)]*\))?/g, "").trim() || "*";
      try {
        if (doc.querySelector(plain)) {
          return true;
        }
      } catch (e) {
        return true;
      }
    }
    return false;
  }

  /** Whether Google's "All" results open with an answer of their own, and its first words. */
  function answerArea(doc) {
    const blocks = answerBlocks(doc);
    if (!blocks) {
      return null;
    }
    const text = blocks.map(visibleText).join(" ");
    return { title: text.slice(0, 80), words: text.split(" ").length };
  }

  /**
   * U1 when Google has an answer of its own: its "All" page with everything hidden but that answer (a clock, a
   * converter, a knowledge panel), which stays Google's live element, so widgets keep working.
   */
  function isolatePanel(probe = false) {
    // Everything that isn't the answer, or on the way down to it, is hidden by one rule, so parts Google adds later
    // (more results as you scroll) stay hidden too.
    const style = document.createElement("style");
    style.textContent = `
      html[data-foundry-panel] body *:not([data-foundry-path], [data-foundry-answer], [data-foundry-answer] *) {
        display: none !important;
      }
      html[data-foundry-panel] body { padding: 8px 0 24px !important; }
    `;
    let marked = false;
    const mark = () => {
      const blocks = answerBlocks(document);
      if (!blocks) {
        return;
      }
      if (!marked && probe) {
        const text = blocks.map(visibleText).join(" ");
        browser.runtime.sendNativeMessage("foundry", {
          type: "panel",
          url: location.href,
          title: text.slice(0, 80),
          words: text.split(" ").length,
          snapshot: "",
        });
      }
      marked = true;
      for (const block of blocks) {
        block.setAttribute("data-foundry-answer", "");
        for (let el = block.parentElement; el && el !== document.documentElement; el = el.parentElement) {
          el.setAttribute("data-foundry-path", "");
        }
      }
      if (!style.isConnected) {
        (document.head || document.documentElement).append(style);
      }
      document.documentElement.setAttribute("data-foundry-panel", "");
    };
    // The page fills in as it loads, and Google may redraw parts of it: mark again for a while.
    const timer = setInterval(mark, 600);
    setTimeout(() => clearInterval(timer), 30000);
    // No card once the page has loaded and its first result is there: the app closes this tab.
    if (probe) {
      const none = () => {
        // Looked for once more first, so a card that came with the first result isn't missed.
        mark();
        if (!marked && firstWebResult(document)) {
          browser.runtime.sendNativeMessage("foundry", { type: "panel-none" });
        } else if (!marked) {
          setTimeout(none, 1500);
        }
      };
      // Usually soon after the page has come (its first result is there); at the latest at 12 s, below.
      setTimeout(none, 3000);
    }
    // Found nothing to keep: say what the page has above its first result, and keep a copy for testing on the Mac.
    setTimeout(() => {
      if (!marked) {
        if (probe) {
          browser.runtime.sendNativeMessage("foundry", { type: "panel-none" });
        }
        browser.runtime.sendNativeMessage("foundry", { type: "aimode-debug", info: { panel: "not found", top: outlineTop(document) } });
        savePage("panel_live", document);
      }
    }, 12000);
    // In a window narrower than a phone, laid out as on a narrow phone and shrunk to fit, as U1's copy is
    // (answerSnapshot); a page that loads full screen stays as Google made it.
    document.addEventListener(
      "DOMContentLoaded",
      () => {
        if (window.innerWidth >= 320) {
          return;
        }
        let viewport = document.querySelector('meta[name="viewport"]');
        if (!viewport) {
          viewport = document.createElement("meta");
          viewport.setAttribute("name", "viewport");
          document.head?.append(viewport);
        }
        viewport.setAttribute("content", "width=320");
      },
      { once: true },
    );
  }

  /** Throws, and stops this page's further fetches from Google, if [response] is Google's "unusual traffic" check. */
  function checkNotBlocked(response) {
    if (response.status === 429 || response.url.includes("/sorry/")) {
      googleSaysWait = true;
      throw new Error(`Google asks to check for unusual traffic (${response.status})`);
    }
  }

  /** What a fetched results page holds, for the log when nothing was found in it. */
  function describe(doc) {
    const headings = [...doc.querySelectorAll('h3, [role="heading"]')].slice(0, 5).map(h => {
      const link = h.closest("a[href]") || h.parentElement?.closest("div")?.querySelector("a[href]");
      return h.textContent.trim().slice(0, 30) + " → " + (link?.getAttribute("href") || "-").slice(0, 50);
    });
    return ` | ${doc.querySelectorAll("a[href]").length} links | ${headings.join(" | ")} | redirect ${followGoto.last || "-"}`;
  }

  /**
   * The top results of the search's own Google window (U1) or Google Images window (U0u0), sent to the app a few
   * times as the page fills in. The app uses them where the AI answer cites nothing of that kind (owner, 2026-12-09:
   * "give at least U2, U0u1, U0l1 even if we don't get any source").
   */
  function reportTop(kind, find) {
    if (!firstLoad()) {
      return;
    }
    let sent = "";
    // Later looks only matter while nothing was found: Google's redirects can be slow on a busy connection.
    const delays = [1500, 4000, 8000, 15000, 25000, 40000, 60000];
    for (const delay of delays) {
      setTimeout(async () => {
        // The app keeps the first report of each kind.
        if (sent || googleSaysWait) {
          return;
        }
        let sources = [];
        let failure = "";
        try {
          sources = await find();
        } catch (e) {
          failure = String(e);
        }
        const text = JSON.stringify(sources);
        if (sources.length && text !== sent) {
          sent = text;
          browser.runtime.sendNativeMessage("foundry", { type: "top-results", kind, query: params.get("q") || "", sources });
        } else if (!sent && delay === delays[delays.length - 1]) {
          // Nothing found: say what the page looked like, for the log.
          const links = document.querySelectorAll("a[href]").length;
          const headings = document.querySelectorAll('h3, [role="heading"]').length;
          const pictures = [...document.images].slice(0, 6).map(i => i.clientWidth + "x" + i.clientHeight).join(" ");
          const first = document.querySelector('a[href] h3, a[href] [role="heading"]')?.closest("a");
          const attributes = first
            ? [...first.attributes].map(a => a.name + "=" + a.value.slice(0, 50)).join(" ").slice(0, 400)
            : "-";
          const seen = "attributes: " + attributes + " | " + [...document.querySelectorAll('h3, [role="heading"]')]
            .slice(0, 6)
            .map(h => h.textContent.trim().slice(0, 24) + " → " + (h.closest("a[href]")?.getAttribute("href") || "-").slice(0, 60))
            .join(" | ");
          browser.runtime.sendNativeMessage("foundry", {
            type: "top-results",
            kind,
            sources: [],
            debug: `none found: ${links} links, ${headings} headings, pictures ${pictures} ${failure} redirect: ${
              followGoto.last || "-"
            } | ${seen}`,
          });
        }
      }, delay);
    }
  }

  /**
   * Page parts that are never results: Google's own header, menus, footer and forms. (A function, not a constant: on
   * Google's results pages this script stops before its later constants are set.)
   */
  function notResults() {
    return 'header, nav, footer, form, [role="navigation"], [role="banner"], [role="contentinfo"]';
  }

  /**
   * The real page behind one of Google's "/goto" links (its results link through them too); null if it can't be told.
   * Stops at the page's headers, without downloading the page itself. One look per link at a time; a failed one is
   * tried again on the next look (a slow first try had dropped Google's first result for good), unless Google
   * refused to say (followGoto.refused).
   */
  function followGoto(href) {
    const cache = (followGoto.cache = followGoto.cache || new Map());
    if (googleSaysWait || followGoto.refused) {
      return Promise.resolve(null);
    }
    if (!cache.has(href)) {
      const attempt = (async () => {
        let found = null;
        try {
          const started = Date.now();
          // Google can take over 8 s to answer these on a busy connection (2026-12-09: every try aborted at 8 s).
          // Urgent: the search's own first result is what U1 and U0 show first (background.js lets it go ahead).
          const answer = await withTimeout(lookUpGoto(href, true), 15000);
          checkNotBlocked(answer);
          const landed = new URL(answer.url);
          followGoto.last = `${answer.status} in ${Date.now() - started} ms ${answer.how} ${landed.href.slice(0, 160)}`;
          if (!isGoogleHost(landed.hostname)) {
            found = landed.href;
          } else {
            // A small page that jumps on by script: the first address in it that isn't Google's own.
            const body = answer.body || "";
            followGoto.last +=
              " | " +
              body
                .slice(0, 50000)
                .replace(/<(style|script)[^>]*>[\s\S]*?<\/\1>/gi, " ")
                .replace(/<[^>]+>/g, " ")
                .replace(/\s+/g, " ")
                .slice(0, 300) +
              " | links: " +
              [...body.matchAll(/href="([^"]{0,120})"/g)].slice(0, 6).map(m => m[1]).join(" ");
            found = outsideAddressIn(body);
            // Google answered with a page of its own that leads nowhere ("Verifying your request…", 2026-12-09, the
            // first search after its robot check lifted): its other links won't say either, and asking again, on
            // every look, only adds to what Google is checking. This page asks no more.
            if (!found) {
              followGoto.refused = true;
            }
          }
        } catch (e) {
          followGoto.last = "failed: " + e;
          // The add-on has paused asking about links (background.js: Google is checking requests): like a refusal.
          if (/checking requests/.test(String(e))) {
            followGoto.refused = true;
          }
        }
        if (!found) {
          cache.delete(href);
        }
        return found;
      })();
      cache.set(href, attempt);
    }
    return cache.get(href);
  }

  /**
   * Google's answer to one of its "/goto" links: {status, url, body}, where it led and, if it stayed on Google, that
   * page's text. Asked of the add-on's background page (background.js), which reads Google's redirect and stops there,
   * without contacting the page behind it; followed through from here if that can't be asked.
   */
  async function lookUpGoto(href, urgent = false) {
    const address = new URL(href, location.href).href;
    let answer;
    try {
      answer = await browser.runtime.sendMessage({ type: "goto", href: address, urgent });
    } catch (e) {
      // No background page to ask: below.
    }
    if (answer && answer.error) {
      throw new Error(answer.error);
    }
    if (answer && answer.url) {
      return { ...answer, how: "redirect read" };
    }
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 15000);
    try {
      const response = await fetch(address, { credentials: "include", signal: controller.signal });
      if (!isGoogleHost(new URL(response.url).hostname)) {
        controller.abort();
        return { status: response.status, url: response.url, body: "", how: "followed" };
      }
      return { status: response.status, url: response.url, body: (await response.text()).slice(0, 200000), how: "followed" };
    } finally {
      clearTimeout(timer);
    }
  }

  /** The first address in a page of Google's that isn't Google's own (where a "/goto" page jumps on to), or null. */
  function outsideAddressIn(body) {
    const clean = body
      .slice(0, 200000)
      .replace(/\\x3d/gi, "=")
      .replace(/\\x26/gi, "&")
      .replace(/\\u003d/gi, "=")
      .replace(/\\u0026/gi, "&")
      .replace(/\\\//g, "/")
      .replace(/&amp;/g, "&");
    for (const match of clean.matchAll(/https?:\/\/[^\s"'<>\\)]+/g)) {
      try {
        const url = new URL(match[0]);
        if (!isGoogleHost(url.hostname) && !isNoise(url) && !/(^|\.)(w3\.org|schema\.org)$/.test(url.hostname)) {
          return url.href;
        }
      } catch (e) {}
    }
    return null;
  }

  /** A result link's real address: Google's "/goto" redirect followed, its "/url" wrapper taken off. */
  function realAddress(href) {
    if (/^\/goto\?|^https:\/\/www\.google\.[a-z.]+\/goto\?/.test(href)) {
      return followGoto(new URL(href, location.href).href);
    }
    const plain = unwrap(href);
    // A "/url" link whose address is a code: followed like "/goto".
    if (!plain && /^\/url\?|^https:\/\/www\.google\.[a-z.]+\/url\?/.test(href)) {
      return followGoto(new URL(href, location.href).href);
    }
    return Promise.resolve(plain);
  }

  /** Google's top results that are plain pages (not Google's own, not videos or pictures). */
  function topPages(doc = document) {
    return topLinks(url => kindOf(url) === "page" && !/(^|\.)youtube\.com$/.test(url.hostname), doc);
  }

  /** Google's top results on youtube.com that are videos (not Shorts), on YouTube's mobile site. */
  function topVideos(doc = document) {
    return topLinks(url => kindOf(url) === "video" && !url.pathname.startsWith("/shorts/"), doc, videoFirst);
  }

  /**
   * How likely a result card is a video, by its words, before its link is followed (each costs a request to Google,
   * and only three are followed): a video's card says "YouTube · channel · 5.6L+ views · 2 months ago"; a channel's
   * says "followers", a hashtag page or a post says neither (2026-12-10: "holi 2027" spent all three on a hashtag
   * page and Shorts). 0 comes first.
   */
  function videoFirst(anchor) {
    const text = visibleText(anchor);
    if (/\b(followers|subscribers)\b|#shorts\b/i.test(text)) {
      return 2;
    }
    return /\bviews\b/i.test(text) ? 0 : 1;
  }

  /**
   * Google's top result that [accept] takes, in Google's order: only one, as only the first is used (owner,
   * 2026-12-09: one instance before the AI's sources). Google's redirects are followed one at a time, stopping at the
   * first result that fits: many at once, for every search, is what sets off Google's "unusual traffic" check.
   */
  async function topLinks(accept, doc = document, rank = null) {
    let candidates = [];
    // A result is a link with a heading in it.
    for (const anchor of doc.querySelectorAll("a[href]")) {
      if (candidates.length >= 8) {
        break;
      }
      const heading = anchor.querySelector('h3, [role="heading"]');
      if (heading && !anchor.closest(notResults()) && !inGoogleStrip(anchor, doc)) {
        candidates.push([anchor.getAttribute("href") || "", heading.textContent, anchor]);
      }
    }
    // The likelier ones first, in Google's order otherwise (a stable sort).
    if (rank) {
      candidates = candidates
        .map((candidate, i) => [rank(candidate[2]), i, candidate])
        .sort((a, b) => a[0] - b[0] || a[1] - b[1])
        .map(ranked => ranked[2]);
    }
    // Some layouts put the heading beside the link: any outside link with some words.
    if (!candidates.length) {
      for (const anchor of doc.querySelectorAll("a[href]")) {
        if (candidates.length >= 8) {
          break;
        }
        if (!anchor.closest(notResults()) && anchor.textContent.trim().length > 12) {
          candidates.push([anchor.getAttribute("href") || "", anchor.textContent]);
        }
      }
    }
    let followed = 0;
    for (const [href, title] of candidates) {
      if (googleSaysWait) {
        break;
      }
      // Only Google's redirects cost a request; at most three per page.
      const costs = /^\/goto\?|^https:\/\/www\.google\.[a-z.]+\/goto\?/.test(href) || (/\/url\?/.test(href) && !unwrap(href));
      if (costs && ++followed > 3) {
        break;
      }
      let url;
      try {
        url = new URL(await realAddress(href));
      } catch (e) {
        continue;
      }
      untranslated(url);
      if (!/^https?:$/.test(url.protocol) || isGoogleHost(url.hostname) || !accept(url)) {
        continue;
      }
      mobileYouTube(url);
      return [{ url: url.href, title: title.replace(/\s+/g, " ").trim().slice(0, 140) }];
    }
    return [];
  }

  /**
   * Google Images' top pictures, as the pictures themselves: Google's link to the full picture if it has one, else
   * the picture its page shows for sharing (og:image; one small fetch), else Google's own copy.
   */
  async function topImages(doc = document) {
    const out = [];
    // Google keeps each result's full-size picture in the page's data as ["https://…", height, width]; the tiles
    // themselves have no links (a viewer opens by script).
    for (const script of doc.scripts) {
      const text = script.textContent;
      if (out.length >= 2 || !text || text.length < 200) {
        continue;
      }
      for (const match of text.matchAll(/\["(https?:\/\/[^"]{10,500}?)",(\d{2,5}),(\d{2,5})\]/g)) {
        if (out.length >= 2) {
          break;
        }
        let url;
        try {
          url = new URL(JSON.parse('"' + match[1] + '"'));
        } catch (e) {
          continue;
        }
        const height = Number(match[2]);
        const width = Number(match[3]);
        if (!goodPicture(url, height, width) || out.some(o => o.url === url.href)) {
          continue;
        }
        out.push({ url: url.href, title: "" });
      }
    }
    if (out.length) {
      return out;
    }
    for (const img of doc.images) {
      if (out.length >= 2) {
        break;
      }
      // A result is a picture with its page linked beside it; in a small window most aren't loaded yet, so the
      // picture's own size can't tell.
      if (img.closest(notResults()) || !landingPage(img) || (img.naturalWidth && img.naturalWidth < 40)) {
        continue;
      }
      let url = null;
      const link = img.closest("a[href]");
      if (link) {
        try {
          const full = new URL(link.href, location.href).searchParams.get("imgurl");
          if (full && /^https?:/i.test(full)) {
            url = full;
          }
        } catch (e) {}
      }
      if (!url && out.length === 0) {
        const page = landingPage(img);
        if (page) {
          url = await pictureOf(page);
        }
      }
      const src = img.getAttribute("data-src") || img.currentSrc || img.src;
      if (!url && /^https?:/i.test(src)) {
        url = src;
      }
      if (url && !out.some(o => o.url === url)) {
        out.push({ url, title: (img.alt || "").replace(/\s+/g, " ").trim().slice(0, 140) });
      }
    }
    return out;
  }

  /** The page a Google Images result comes from: an outside link near the picture. */
  function landingPage(img) {
    let box = img;
    for (let level = 0; level < 6 && box; level++, box = box.parentElement) {
      const page = box.getAttribute?.("data-lpage");
      if (page) {
        return page;
      }
      for (const anchor of box.querySelectorAll("a[href]")) {
        try {
          const url = new URL(unwrap(anchor.getAttribute("href") || "") || "", location.href);
          if (/^https?:$/.test(url.protocol) && !isGoogleHost(url.hostname)) {
            return url.href;
          }
        } catch (e) {}
      }
    }
    return null;
  }

  /** The picture a page shows when it is shared (its og:image), from its HTML; null if none. */
  async function pictureOf(page) {
    const pictures = (pictureOf.cache = pictureOf.cache || new Map());
    if (pictures.has(page)) {
      return pictures.get(page);
    }
    let found = null;
    try {
      const controller = new AbortController();
      setTimeout(() => controller.abort(), 6000);
      const response = await fetch(page, { credentials: "omit", signal: controller.signal });
      const html = (await response.text()).slice(0, 400000);
      const doc = new DOMParser().parseFromString(html, "text/html");
      const meta = doc.querySelector(
        'meta[property="og:image"], meta[property="og:image:url"], meta[name="og:image"], meta[name="twitter:image"]',
      );
      const content = meta?.getAttribute("content");
      if (content) {
        found = new URL(content, page).href;
      }
    } catch (e) {}
    pictures.set(page, found);
    return found;
  }

  /**
   * YouTube redirects www to m on phones, and Foundry's "open in the YouTube app?" check stops that redirect in a
   * window that isn't the selected tab, so go straight to the mobile site.
   */
  /**
   * A page as Google Translate serves it (www-site-com.translate.goog/…?_x_tr_sl=en&_x_tr_tl=hi…) becomes the page
   * itself. Google links some results that way when it guesses the reader wants another language (2026-12-10: an
   * English search for a recipe got its first result translated into Hindi); the search was in the page's language,
   * and Google's proxy is one more Google request per page.
   */
  function untranslated(url) {
    const proxy = /^(.+)\.translate\.goog$/.exec(url.hostname);
    if (!proxy) {
      return;
    }
    // Google writes the site's dots as "-" and its own hyphens as "--".
    url.hostname = proxy[1].replace(/--/g, "\u0000").replace(/-/g, ".").replace(/\u0000/g, "-");
    for (const key of [...url.searchParams.keys()]) {
      if (key.startsWith("_x_tr_")) {
        url.searchParams.delete(key);
      }
    }
  }

  function mobileYouTube(url) {
    if (url.hostname === "youtu.be") {
      const id = url.pathname.slice(1);
      url.href = "https://m.youtube.com/watch?v=" + id + url.search.replace(/^\?/, "&");
    } else if (url.hostname === "youtube.com" || url.hostname === "www.youtube.com") {
      url.hostname = "m.youtube.com";
    }
  }

  /** Where each "/goto" card link really leads, once followed; null while still being followed. */
  const gotoTargets = new Map();

  /**
   * Follows one of Google's "/goto" card links in the background to learn the real address (owner, 2026-12-06:
   * "5 Things You Didn't Know About Ducks!" sat in the answer's end strip behind such a link and never reached U1).
   * The extension may read across sites, so the final address after the redirects is visible.
   */
  function resolveGoto(href) {
    if (gotoTargets.has(href)) {
      return gotoTargets.get(href);
    }
    gotoTargets.set(href, null);
    // Usually Google's redirect names the real page (read without contacting it, see lookUpGoto); else the "/goto"
    // page answers 200 with a tiny page that jumps on by script or meta refresh: the first address in it that isn't
    // Google's own.
    lookUpGoto(href)
      .then(answer => {
        const landed = new URL(answer.url);
        gotoTargets.set(href, isGoogleHost(landed.hostname) ? outsideAddressIn(answer.body || "") || "" : landed.href);
      })
      .catch(e => {
        gotoTargets.set(href, "");
      });
    return null;
  }

  /**
   * The answer's cards and chips by their spoken label (owner, 2026-12-06: cards carry aria-label="title, site, …",
   * and ", video" marks a video). A second way in besides Google's data, in case that changes. Links through Google's
   * redirects are followed like the end cards.
   */
  function labelledCards() {
    const bubble = questionBubble();
    const cards = [];
    function add(anchor, video) {
      const label = anchor.getAttribute("aria-label") || "";
      let raw = anchor.getAttribute("href") || "";
      if (!raw || raw.startsWith("#") || raw.startsWith("javascript")) {
        // A card without a usable link: its YouTube thumbnail still names the video.
        const thumb = /ytimg\.com\/vi(?:_webp)?\/([\w-]{11})\//.exec(anchor.outerHTML);
        raw = thumb ? "https://www.youtube.com/watch?v=" + thumb[1] : "";
      }
      if (!raw) {
        return;
      }
      const viaGoogle = raw.startsWith("/goto") || (raw.startsWith("/url") && !/[?&]q=https?/.test(raw));
      cards.push({
        href: viaGoogle ? location.origin + raw : raw,
        title: label.split(",")[0].trim().slice(0, 140),
        via: "label",
        goto: viaGoogle,
        video,
      });
    }
    // Videos: exactly the owner's search, a[aria-label*=", video"], anywhere on the page (2026-12-06).
    // "i": cards say both ", video" and ", Video".
    const videos = new Set(document.querySelectorAll('a[aria-label*=", video" i]'));
    videos.forEach(anchor => add(anchor, true));
    // Other labelled links inside the answer (pages), after the videos.
    for (const anchor of document.querySelectorAll('a[aria-label*=", "]')) {
      if (!videos.has(anchor) && inAnswer(anchor, bubble)) {
        add(anchor, false);
      }
    }
    return cards;
  }

  function collect() {
    const seen = new Set();
    const sources = [];
    /** How often the answer cites each address, to put the pages it leans on most first (U2, U3…). */
    const cited = new Map();
    const labelled = new Set();
    /** Addresses the answer's video cards point at. */
    const videoKeys = new Set();
    const titles = new Map();
    const passages = new Map();
    const all = addressesInOrder();
    for (const { href: given, title, via, goto, video } of all) {
      const raw = goto ? resolveGoto(given) : given;
      if (!raw) {
        continue;
      }
      const href = unwrap(raw);
      if (!href || !/^https?:/.test(href)) {
        continue;
      }
      const url = new URL(href);
      untranslated(url);
      if (isGoogleHost(url.hostname) || isNoise(url)) {
        continue;
      }
      // The sentence Google cites, when its link points at one (#:~:text=…): the window opens there.
      const passage = citedText(url.hash);
      url.hash = "";
      mobileYouTube(url);
      // One YouTube video, one window: a Short and the same video's watch link count once.
      const youtubeId = /(?:\/shorts\/|[?&]v=)([\w-]{11})/.exec(url.href);
      const key = /(^|\.)youtube\.com$/.test(url.hostname) && youtubeId ? "yt:" + youtubeId[1] : url.href;
      if (via === "citation") {
        cited.set(key, (cited.get(key) || 0) + 1);
      }
      if (passage && !passages.has(key)) {
        passages.set(key, passage);
      }
      if (via === "label" || via === "link") {
        labelled.add(key);
      }
      if (video) {
        videoKeys.add(key);
      }
      // A later mention names it better than an earlier one: a card or the video's own label beats the paragraph
      // that cited it (owner, 2026-12-06: "5 Things…" was titled "Wikipedia" from a shared paragraph). Plain links
      // only name what nothing else has.
      const better = via === "label" || via.endsWith("-card") || via === "list";
      if (title && (better || !titles.has(key))) {
        titles.set(key, title);
      }
      if (seen.has(key)) {
        continue;
      }
      seen.add(key);
      // Videos are only the answer's own video cards, a[aria-label*=", video"] (owner, 2026-12-06); anything else
      // is an image by its file type, or a page (U2, U3…), whatever site it is on.
      let kind = video ? "video" : kindOf(url) === "image" ? "image" : "page";
      if (kind === "page" && typeOf(url.href) === "image") {
        kind = "image";
      }
      sources.push({ url: url.href, title, kind, via, key });
    }
    // A source first met as a plain citation is still a video when its card says so.
    for (const source of sources) {
      if (videoKeys.has(source.key)) {
        source.kind = "video";
      }
    }
    const weight = source => cited.get(source.key) || 0;
    const pages = sources.filter(source => source.kind === "page");
    const order = new Map(pages.map((source, index) => [source, index]));
    // Pages you can read in the window come first: a video, a social post or a thread the answer cites in its text
    // has no reading view, and each one ahead of an article cost a swipe (owner, 2026-12-09: the key index is the
    // clicks between a search and what you wanted). Then the answer's own order: most cited first.
    const noReadingView = source => (/(^|\.)(youtube\.com|youtu\.be|facebook\.com|instagram\.com|tiktok\.com|x\.com|twitter\.com|reddit\.com|pinterest\.[a-z.]+|threads\.net)$/.test(new URL(source.url).hostname) ? 1 : 0);
    pages.sort((a, b) => noReadingView(a) - noReadingView(b) || weight(b) - weight(a) || order.get(a) - order.get(b));
    let next = 0;
    return sources
      .map(source => (source.kind === "page" ? pages[next++] : source))
      .map(({ key, ...rest }) => ({
        ...rest,
        title: titles.get(key) || rest.title,
        labelled: labelled.has(key),
        passage: passages.get(key) || "",
      }));
  }

  let lastCount = -1;
  let stillTicks = 0;
  let lastWords = -1;
  let quietTicks = 0;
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

  let revealed = false;

  /**
   * Scrolls to the end of the page and walks every sideways strip after the question one screen at a time, so lazily
   * built cards get built (owner, 2026-12-06: a video in the end strip never reached U1 on the phone).
   */
  function revealEnd() {
    window.scrollTo(0, document.documentElement.scrollHeight);
    const bubble = questionBubble();
    for (const el of document.body.querySelectorAll("*")) {
      if (el.scrollWidth <= el.clientWidth + 20 || el.clientWidth === 0) {
        continue;
      }
      const overflow = getComputedStyle(el).overflowX;
      if ((overflow !== "auto" && overflow !== "scroll") || !inAnswer(el, bubble)) {
        continue;
      }
      for (let step = 1; step <= 8; step++) {
        setTimeout(() => (el.scrollLeft += el.clientWidth), step * 300);
      }
    }
  }

  /** What the app has been told: each source with its kind, title and label, so any change is sent again. */
  function signature(sources) {
    return sources.map(source => [source.url, source.kind, source.title, source.labelled].join("|")).join("\n");
  }
  let sentSignature = "";

  function send(sources, done) {
    sentSignature = signature(sources);
    sentCount = sources.length;
    browser.runtime.sendNativeMessage("foundry", { type: "aimode-sources", query, sources, done });
  }

  /**
   * Sends the sources as soon as the answer cites some, and again whenever the list grows, so the first windows fill
   * while the answer is still streaming (the app only ever adds windows after the ones it has). When the list has held
   * still for a few checks, or at the give-up, it sends a last time with `done`.
   */
  /**
   * After the last word, keeps looking for a minute: the end strip's cards and their labels can appear after the
   * list held still, and the "/goto" links take a moment to follow (owner, 2026-12-06: one "duck" search got them,
   * the next didn't). Anything new is sent as it turns up.
   */
  function lateWatch(count) {
    const until = Date.now() + LATE_WATCH_MS;
    (function look() {
      const sources = collect();
      // Also when a source turns out to be a video card, or gets its title, after it was sent.
      if (signature(sources) !== sentSignature) {
        send(sources, true);
      }
      if (Date.now() < until) {
        setTimeout(look, TICK_MS * 2);
      }
    })();
  }

  /**
   * The answer has had its time but no source was found: tell the app (logcat, tag FoundryAiMode) what the page holds,
   * to see what Google changed (2026-12-09: on the owner's phone the answer gave none of the sources the emulator gets).
   */
  let diagnosed = false;
  function diagnose() {
    const html = document.documentElement.innerHTML;
    const links = [...document.querySelectorAll("a[href]")];
    const external = links.filter(a => {
      try {
        return !isGoogleHost(new URL(a.href).hostname);
      } catch (e) {
        return false;
      }
    });
    const named = el => (el.getAttribute("aria-label") || el.textContent || "").replace(/\s+/g, " ").trim().slice(0, 40);
    const info = {
      comments: (html.match(/<!--/g) || []).length,
      citationData: (html.match(/TgQPHd/g) || []).length,
      pipes: (html.match(/\|\|\|/g) || []).length,
      links: links.length,
      external: external.length,
      goto: links.filter(a => /\/goto\?/.test(a.getAttribute("href") || "")).length,
      labelled: document.querySelectorAll('[aria-label*=", "]').length,
      videoCards: document.querySelectorAll('a[aria-label*=", video" i]').length,
      signedIn: !!document.querySelector('a[href*="SignOutOptions"], [aria-label*="Google Account"]'),
      words: (document.body?.innerText || "").split(/\s+/).length,
      firstExternal: external.slice(0, 3).map(a => a.href.slice(0, 80)),
      sample: (html.match(/<!--[^>]{0,40}\|\|\|[\s\S]{0,100}/) || [""])[0].slice(0, 140),
      dataUrls: (html.match(/data-[a-z-]+="https?:\/\/(?!www\.google)[^"]{5,80}"/g) || []).slice(0, 3),
      chips: [...document.querySelectorAll('[role="button"], button')]
        .filter(b => /source|link|\+\d/i.test(named(b)))
        .slice(0, 6)
        .map(named),
    };
    // A longer look at the answer's source data: where its addresses are, and how they are written.
    const walker = document.createTreeWalker(document, NodeFilter.SHOW_COMMENT);
    const data = [];
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (node.data.startsWith("TgQPHd")) {
        data.push(node.data);
      }
    }
    const all = data.join("\n");
    info.firstData = (data[0] || "").slice(0, 900);
    info.listData = (data.find(d => !d.startsWith("TgQPHd|||")) || "").slice(0, 400);
    info.http = (all.match(/https?:/gi) || []).length;
    info.escapedHttp = (all.match(/https?(\\u003a|%3A)|\\u002f\\u002f|%2F%2F/gi) || []).length;
    info.httpAt = [...all.matchAll(/.{0,40}(https?:|https?%3A|https?\\u003a).{0,60}/gi)].slice(0, 3).map(m => m[0]);
    info.scriptsWithHttp = [...document.scripts].filter(script => /https?:\/\/(?!www\.google|www\.gstatic|ssl\.gstatic|fonts\.)/.test(script.textContent)).length;
    browser.runtime.sendNativeMessage("foundry", { type: "aimode-debug", info });
  }

  function tick() {
    const sources = collect();
    // Only when testing (debug pages on): it runs several patterns over the whole page (audit item 14).
    if (!diagnosed && sources.length === 0 && Date.now() - started > 30000) {
      diagnosed = true;
      savePage.wanted?.then(on => {
        if (on === true) {
          try {
            diagnose();
          } catch (e) {}
        }
      });
    }
    stillTicks = sources.length === lastCount ? stillTicks + 1 : 0;
    lastCount = sources.length;
    const words = document.body ? document.body.textContent.length : 0;
    quietTicks = words === lastWords ? quietTicks + 1 : 0;
    lastWords = words;
    const citedNothing = sources.length === 0 && quietTicks >= QUIET_TICKS && Date.now() - started >= QUIET_MIN_MS;
    const finished = (sources.length > 0 && stillTicks >= STILL_TICKS) || citedNothing;
    const timedOut = Date.now() - started >= GIVE_UP_MS;
    if (finished && !revealed) {
      // Before the last word: bring the end of the answer into view, so the cards Google only builds when seen
      // (the swipeable strip of recommended pages and videos) exist, then keep reading until the list holds still.
      revealed = true;
      revealEnd();
      stillTicks = 0;
      quietTicks = 0;
      setTimeout(tick, TICK_MS);
      return;
    }
    if (finished || timedOut) {
      send(sources, true);
      scrollToAnswer();
      lateWatch(sources.length);
      return;
    }
    if (sources.length > 0 && signature(sources) !== sentSignature) {
      send(sources, false);
    }
    setTimeout(tick, TICK_MS);
  }

  setTimeout(tick, TICK_MS);
})();
