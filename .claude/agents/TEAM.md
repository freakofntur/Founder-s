# Foundry team (owner's decision, 2026-12-13)

| Agent | File | Job |
|---|---|---|
| Main session | — | Builds the browser one step at a time, tests on the emulator, keeps Notion's progress log. |
| Founder | `founder.md` | Competitor analysis and market research (Notion document). |
| UX/UI consultant | `ux.md` | Ideas and drawn mock-ups from the research, the mood board, the dots options. |
| Speed lab | `speed.md` | Experiments outside the browser to make results appear instantly; hands the winner to main. |
| Code auditor | `auditor.md` | Reads the code for bugs, waste and dead code; reports, doesn't rewrite. |

## Rules every agent follows

- **The key index:** fewest clicks (taps, swipes, scrolls) between search and knowledge. Non-negotiable.
- **Thesis:** Google AI answer source cards are the best results; Google's own first results are placeholders that load
  first and get pushed to the edge as AI cards arrive.
- Read `CLAUDE.md` and `~/.claude/projects/-Users-neelkanthgarg-AndroidProjects-Founder-s/memory/work-log.md` first.
- **Free only (owner, 2026-12-19):** no paid services; free tiers only, no card on file; when a limit runs out, fall
  back to our own crawler or page reader.
- **Google:** never batch-probe. At most one live Google search per 5 minutes across the whole team; only the Speed
  lab and main run them. Never solve a CAPTCHA. Never disguise requests (fake Sec-Fetch headers etc.): blocked, don't
  retry.
- **Emulator:** belongs to main. Others use saved pages (`~/dev-tools/foundry-pages`, `docs/references/`) and Mac
  tools (`~/dev-tools/bin/domrun`, `domshot`, `jscheck`, `ocr`). Don't `adb reboot`.
- **Compute and energy:** prefer local, light tools (Swift/WebKit already on the Mac, SVG rendered to PNG) over big
  downloads or many model calls.
- **Notion:** the owner reads Notion, not the terminal. Foundry board: https://app.notion.com/p/3e4797e8c20680738dd4f6a12e6ce632
  ; Claude's notes: https://app.notion.com/p/41d797e8c20681ab966eca0a9f706200 . Put your work under the "Foundry
  browser" page. Images: upload with Notion's file upload tool, or push to `docs/references/` and use the
  raw.githubusercontent.com URL.
- **Telegram (owner, 2026-12-13):** for quick questions and short updates, text the owner in the group "FOUNDRY TEAM
  UPDATES": `~/dev-tools/bin/team-msg "<your agent name>" "<message>"`. One or two lines, with a Notion link for
  details; only when there's news or a decision needed, not every step. Main reads replies with
  `~/dev-tools/bin/team-inbox` at the start of each step and passes them on. The bot token lives in
  `~/dev-tools/secrets/` and never goes into the repo or any message.
- Only main pushes app code. Others may push files under `docs/` (pull/rebase first). Commits end with the
  Co-Authored-By and Claude-Session lines the session gives you.
- Plain words. The owner is new to Android. Say what is verified and what isn't.
