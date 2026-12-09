"use strict";

/**
 * Foundry's background page. It tells where one of Google's "/goto" result links leads by reading Google's redirect
 * itself and stopping there, so the page behind the link isn't contacted (2026-12-09: following a link through to its
 * page took 2–4 s of U1's wait, the time that page's own site took to answer). Content scripts (aimode.js) ask with
 * {type: "goto", href, urgent} and get {status, url, body}: where it led, and Google's text if it stayed on Google.
 *
 * Only this page's own requests are watched (tabId -1): a tap on a result in a page is never touched.
 */

const OWN = browser.runtime.getURL("");
const WATCHED = { urls: ["https://www.google.com/*"], types: ["xmlhttprequest"], tabId: -1 };
/** How long an answer is kept for other pages that ask about the same link (U1's and the AI's). */
const KEEP_MS = 10 * 60 * 1000;
/** Google can take over 8 s to answer these on a busy connection. */
const TIMEOUT_MS = 15000;

/** Each of this page's requests by id: the address first asked for (a redirect keeps the id). */
const asked = new Map();
/** Where an asked-for address leads, once Google's redirect has said. */
const targets = new Map();
/** Google's answers by "/goto" address. */
const answers = new Map();
/**
 * Until when no link is asked about: Google answered one with a check of its own ("Verifying your request…",
 * 2026-12-10, twice in 35 minutes of testing), the step before its robot check ("unusual traffic"), which would stop
 * every search on the network for an hour or more. Every page asks here, so one pause covers them all.
 */
let pauseUntil = 0;
const PAUSE_MS = 5 * 60 * 1000;
const LONG_PAUSE_MS = 30 * 60 * 1000;

function isGoogleHost(host) {
  return /(^|\.)google\.[a-z.]+$/.test(host);
}

function isOwn(details) {
  return (details.originUrl || "").startsWith(OWN);
}

browser.webRequest.onBeforeRequest.addListener(details => {
  if (isOwn(details) && !asked.has(details.requestId)) {
    asked.set(details.requestId, details.url);
  }
}, WATCHED);

browser.webRequest.onHeadersReceived.addListener(
  details => {
    if (!isOwn(details) || details.statusCode < 300 || details.statusCode >= 400) {
      return {};
    }
    const location = (details.responseHeaders || []).find(h => h.name.toLowerCase() === "location");
    let target;
    try {
      target = new URL(location.value, details.url);
    } catch (e) {
      return {};
    }
    // Google's own next step (another of its redirects, or its robot check): let it go on.
    if (isGoogleHost(target.hostname)) {
      return {};
    }
    targets.set(asked.get(details.requestId) || details.url, target.href);
    return { cancel: true };
  },
  WATCHED,
  ["blocking", "responseHeaders"],
);

const forget = details => asked.delete(details.requestId);
browser.webRequest.onCompleted.addListener(forget, WATCHED);
browser.webRequest.onErrorOccurred.addListener(forget, WATCHED);

async function ask(href) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);
  try {
    const response = await fetch(href, { credentials: "include", signal: controller.signal });
    // Not a redirect off Google: a page of Google's own (one that jumps on by script, its "Verifying your request…"
    // check, or its robot check), for the asking page to read.
    const stayed = isGoogleHost(new URL(response.url).hostname);
    const body = stayed ? (await response.text()).slice(0, 200000) : "";
    if (response.status === 429 || response.url.includes("/sorry/")) {
      pauseUntil = Date.now() + LONG_PAUSE_MS;
    } else if (/Verifying your request|unusual traffic/i.test(body)) {
      pauseUntil = Date.now() + PAUSE_MS;
    }
    return { status: response.status, url: response.url, body };
  } catch (e) {
    // Stopped at the redirect (above): where it pointed.
    const target = targets.get(href);
    return target ? { status: 302, url: target, body: "" } : { error: String(e) };
  } finally {
    clearTimeout(timer);
    targets.delete(href);
  }
}

/**
 * Lookups take turns: one at a time, about half a second apart. An AI answer's source cards all wanted theirs at once
 * (9 within a second or two for a football search, on top of the quick read's), and a burst like that is what Google
 * checks ("Verifying your request…", 2026-12-10). Results come a little later; the cards' windows sit further right.
 */
const waiting = [];
let busy = false;
let lookups = 0;
const GAP_MS = 400;

/**
 * Runs [task] in its turn. An urgent one (the search's own first results, which U1 and U0 show first) goes ahead of
 * the others still waiting (the AI's cards, whose windows sit further right).
 */
function inTurn(task, urgent) {
  return new Promise(resolve => {
    const at = urgent ? waiting.findIndex(item => !item.urgent) : -1;
    waiting.splice(at < 0 ? waiting.length : at, 0, { task, resolve, urgent });
    nextTurn();
  });
}

async function nextTurn() {
  if (busy || !waiting.length) {
    return;
  }
  busy = true;
  const { task, resolve } = waiting.shift();
  try {
    resolve(await task());
  } catch (e) {
    resolve({ error: String(e) });
  }
  setTimeout(() => {
    busy = false;
    nextTurn();
  }, GAP_MS + Math.random() * 300);
}

const PAUSED = { error: "Google is checking requests: links aren't asked about for a few minutes" };

browser.runtime.onMessage.addListener(message => {
  if (!message || message.type !== "goto" || !/^https:\/\/www\.google\.com\/goto\?/.test(message.href || "")) {
    return undefined;
  }
  let answer = answers.get(message.href);
  if (!answer && Date.now() < pauseUntil) {
    return Promise.resolve(PAUSED);
  }
  if (!answer) {
    // A lookup that waited its turn while a pause began isn't made either.
    answer = inTurn(() => (Date.now() < pauseUntil ? PAUSED : ask(message.href)), message.urgent === true);
    // For the log (logcat, GeckoConsole): how many lookups a search makes, and when.
    const started = Date.now();
    const number = ++lookups;
    answer.then(result =>
      console.info(`Foundry link lookup ${number}: ${result.error || result.status} after ${Date.now() - started} ms`),
    );
    answers.set(message.href, answer);
    setTimeout(() => answers.delete(message.href), KEEP_MS);
    // A failure isn't kept: the next page to ask tries again.
    answer.then(result => {
      if (!result.url) {
        answers.delete(message.href);
      }
    });
  }
  return answer;
});
