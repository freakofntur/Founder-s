# Speed lab: making results show up instantly

Speed lab hand-off for main (2026-12-13). The goal is to show results in the Group view as fast as typing an address
opens a page. All experiments ran on the Mac (saved Google pages in `~/dev-tools/foundry-pages`, WebKit tools, curl
on non-Google sites), plus the emulator log of a real search ("diwali 2027 date", 10 Dec, ext 3.59,
`scratchpad/timing.log`). Scripts are in `~/dev-tools/foundry-qa/speed/` (card.js = the snippet card).

## Where the time goes now (one real search, emulator)

Seconds after Enter:

| Step | At | Took |
|---|---|---|
| Extension installed (first search after the app starts) | 1.0 | 0.8 s, with the AI tab waiting |
| AI Mode tab created | 1.4 | |
| AI page starts, aimode.js fetches Google's pages ahead | 1.8 | |
| First `/goto` lookup done | 2.8 | |
| U0u1 picture found (2 Google Images reads in a row: 190 KB + 879 KB) | 3.5 | |
| U2 page found (All page, 291 KB read + `/goto`) | 3.9 | |
| U2 window's tab created | 4.2 | |
| U0l1 video found (its `/goto` waited in the lookup queue) | 5.6 | |
| **U2 reading view shown** (new content process, page start, `window.stop`, page fetched again, Readability) | **7.8** | 3.6 s after its tab |

The window's own loading (3.6 s) is the largest single piece. Google's reading and parsing are not: parsing the All
page takes 2–8 ms on the Mac (3 runs, 16 pages).

## Results

Each idea measured 3 runs, median, unless said. Mac numbers are faster than a phone; the emulator column is the
log above.

| Idea | Before | After | Cost |
|---|---|---|---|
| A. Snippet card first: U2 shows Google's own title, site and snippet from the All page (no `/goto`, no page load) | U2 readable at 7.8 s | ~3.3 s (when the first result is read; card built in ≤1 ms on all 16 saved pages; 15/16 had a snippet) | None: no extra request. Card is a `data:` copy like U1's answer copy |
| B. Install the extension when the app starts, not on the first search | AI tab at 1.4 s | ~0.4 s (est.) on the first search after each app start | None at search time; a little work at app start |
| C. Fetch a result page once, in the extension, as soon as its address is known; show the reading view as a copy | 3.6 s from tab to reading view (tab, process, page start, stop, 2nd fetch) | Mac: fetch + Readability median 0.5 s (0.1–1.3 s, 5 sites) | Same data as lite today (less: one fetch, not two) |
| D. Picture placeholder from Google Images' inline thumbnail | full picture address ~600 KB into the page (10/10 pages); flickr then photos read in turn | first inline thumbnail at ~124 KB (9/10 pages) | Less data; thumbnail is small (3–16 KB), full picture swaps in later |
| E. Preconnect to the result's site (host is shown in Google's result before `/goto`) | DNS+TCP+TLS 25–720 ms (cold) | 0 | Tiny. Small gain |
| F. Raw text scan instead of DOMParser every 48 KB | 2–8 ms | <1 ms | Not worth changing (Mac; phone maybe 10× but still <0.1 s) |
| G. DuckDuckGo as a faster placeholder source (real addresses, no `/goto`) | — | Blocked: DDG answered with its duck CAPTCHA | Not usable |

Live Google from the Mac: one try (Safari's engine, no cookies, 6+ minutes after the last team search). Google
answered in 0.1 s with a 46 KB page that has no results (a script-only shell), so Google's own timing can't be
measured from the Mac without disguising the client. Not repeated. Google timings above come from the emulator log.

## Recommendation: build A first

**A. Snippet card first** gives the biggest gain for no extra network and no Google risk, and fits the thesis (Google's
first results are placeholders; the card *is* the knowledge of the first result, often the answer itself: "In 2027,
Holika Dahan is observed on Monday, 22 March 2027").

What to change:

1. `aimode.js`, in `prefetchTops` → `look("page")` `find`: when `firstWebResult(doc)` is found, before `topPages`
   (which waits for `/goto`), build a card from the result's box: heading text, site name, snippet text (code in
   `~/dev-tools/foundry-qa/speed/card.js`, 10 lines), and the favicon if inline. Send it to the app as
   `{type: "top-card", kind: "page", title, site, snippet}`.
2. `FoundrySearchGroups.kt`: on `top-card`, add the U2 filler window at once with a copy page (same as `answerCopies` /
   `pageAddress` / `COPY_LOAD_FLAGS` for U1), keyed so the real address replaces it when `top-results` arrives: the
   window keeps its place, the tab's copy stays until the window is opened (`goLive` loads the real page) or the
   reading view is ready.
3. Same for the next 2–3 results if cheap (all are in the same bytes).

Expected: first readable window about 4.5 s sooner on the emulator (7.8 → ~3.3 s); with B, ~4.3 s sooner on a first
search after app start.

Then B (one line at app start: call `FoundryAiMode.withExtension(engine) {}` when the browser starts), then C, then D.

## Not verified

- No phone measurements. The emulator timeline is one search.
- The card's look in a narrow window (draw it with `domshot` before shipping).
- C's real-phone time (the Mac fetches on fast Wi-Fi).
