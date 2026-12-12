#!/usr/bin/env python3
"""Ideas from Founder's competitor research, drawn on the Group view (same screen as the dots mock-ups).

Usage: python3 ideas.py OUTDIR -> OUTDIR/idea-<n>.html; render with domshot at 824x1830.
"""
import sys, pathlib
from dots import (CSS, C, PILL, LIT, DIM, PX, PY, GAP, UW, U_H, LX, LY, LW, L_H, L_DOTS_Y, U_ROW, U_LIT,
                  u0, u1, search_pill, status_pill, dots_pill, l_dots_now)


def shell(label, inner):
    return (f'<!doctype html><html><head><meta charset="utf-8"><style>{CSS}'
            '.num{position:absolute;width:22px;height:22px;border-radius:50%;background:#f2f2f4;color:#111;font-size:12px;'
            'font-weight:800;display:flex;align-items:center;justify-content:center;box-shadow:0 1px 4px rgba(0,0,0,.6)}'
            '.cite{display:inline-flex;width:15px;height:15px;border-radius:50%;background:#55555e;color:#fff;font-size:9px;'
            'font-weight:800;align-items:center;justify-content:center;vertical-align:1px;margin-left:2px}'
            '.hl{background:rgba(255,152,0,.22);border-radius:4px;box-shadow:0 0 0 2px rgba(255,152,0,.22)}'
            '.chip{display:inline-block;border:1px solid #6a6a73;border-radius:9px;padding:7px 11px;margin:0 6px 0 0;font-size:12px;'
            'background:rgba(28,28,32,.95);white-space:nowrap}'
            '.sk{background:#33333a;border-radius:4px;height:8px;margin:7px 0}'
            '</style></head><body><div class="phone"><div class="status"><span>11:05</span><span>▾ ▮</span></div>'
            '<div class="tray"><i></i><i></i><i></i><i></i></div>'
            f'{inner}<div class="badge">{label}</div></div></body></html>')


def panel():
    return f'<div class="panel" style="left:{PX}px;top:{PY}px;width:396px;height:800px"></div>'


def l0_text(body):
    return (f'<div class="win" style="left:{LX}px;top:{LY}px;width:{LW}px;height:{L_H}px;background:#1c1c20">'
            '<div class="icon" style="background:#fff;color:#4285f4">G</div>'
            f'<div class="txt" style="top:40px;font-size:13px;line-height:20px">{body}</div>'
            f'<div class="frame" style="inset:0;border-color:{C["ai"]}"></div></div>')


ANSWER = ("Pune has short, steep treks on all sides. The best-loved for most walkers:<br><br>"
          "<b>• Rajmachi</b> (Lonavala): easy, 15 km, two forts, best in the monsoon.{c1}<br>"
          "<b>• Sinhagad</b>: 2–3 h up from Atkarwadi; busy at weekends.{c2}<br>"
          "<b>• Rajgad</b>: hard, a full day; the view from Balekilla.{c3}<br>"
          "<b>• Tikona</b>: short and steep, good for beginners.{c4}<br>")


def note(text, top=330, left=214, width=180):
    return f'<div class="note" style="left:{left}px;top:{top}px;width:{width}px">{text}</div>'


def idea1():
    """Numbered tiles that match the answer's citations; the on-screen source's sentence is lit."""
    cite = lambda n: f'<span class="cite">{n}</span>'
    body = ANSWER.format(c1=cite(1), c2=cite(2), c3=cite(3), c4=cite(4)).replace(
        "<b>• Rajmachi</b> (Lonavala): easy, 15 km, two forts, best in the monsoon.",
        '<span class="hl"><b>• Rajmachi</b> (Lonavala): easy, 15 km, two forts, best in the monsoon.</span>')
    ux = PX + 2 * GAP + UW
    inner = (panel() + u0(PX + GAP, PY + GAP, UW, U_H, True) + u1(ux, PY + GAP, UW, U_H)
             + f'<div class="num" style="left:{ux + UW - 30}px;top:{PY + GAP + 8}px">1</div>'
             + l0_text(body) + status_pill(LX + LW / 2 - 95, LY + 6, 190)
             + search_pill(LX + 10, LY + L_H - 58, LW - 20) + l_dots_now()
             + note("Tile 1 = citation 1. The sentence it supports lights up in L0. Tap a citation number: the U row jumps to that page (1 tap, no counting dots).", top=300)
             + f'<div class="abs" style="left:{ux - 40}px;top:{PY + 60}px;width:40px;height:2px;background:transparent"></div>')
    return shell("Idea 1", inner)


def idea2():
    """Follow-up chips over the search box: the next question in one tap."""
    body = ANSWER.format(c1="", c2="", c3="", c4="")
    chips = ["Easiest for beginners?", "Best in winter", "How to reach Rajmachi", "Night treks"]
    strip = (f'<div class="abs" style="left:{LX + 10}px;top:{LY + L_H - 100}px;width:{LW - 10}px;overflow:hidden;white-space:nowrap">'
             + "".join(f'<span class="chip">{c}</span>' for c in chips) + '</div>')
    inner = (panel() + u0(PX + GAP, PY + GAP, UW, U_H, True) + u1(PX + 2 * GAP + UW, PY + GAP, UW, U_H)
             + l0_text(body) + status_pill(LX + LW / 2 - 95, LY + 6, 190)
             + strip + search_pill(LX + 10, LY + L_H - 58, LW - 20)
             + note("Follow-ups from Google's answer ('People also ask', AI suggestions) as chips above the search box. One tap = a new search, no typing. Swipe the chips sideways for more.", top=300))
    return shell("Idea 2", inner)


def idea3():
    """Overview: a search group's card shows the answer's first line and its sources' icons."""
    def card(x, y, q, line, icons, n):
        ic = "".join(f'<i class="dot" style="width:18px;height:18px;margin-right:4px;background:{b};color:#fff;font-style:normal;'
                     f'font-size:9px;font-weight:700;display:flex;align-items:center;justify-content:center">{t}</i>' for t, b in icons)
        return (f'<div class="abs" style="left:{x}px;top:{y}px;width:186px;height:250px;border-radius:16px;background:#26262c;'
                f'border:2px solid {C["ai"]};padding:10px;overflow:hidden">'
                f'<div style="font-size:13px;font-weight:700;color:#fff;margin-bottom:6px">{q}</div>'
                f'<div style="font-size:11.5px;line-height:15px;color:#d0d0d6">{line}</div>'
                f'<div style="position:absolute;left:10px;bottom:36px;display:flex">{ic}</div>'
                f'<div style="position:absolute;left:10px;bottom:12px;font-size:10px;color:#9a9aa2">{n} pages · 2 h ago</div></div>')
    icons = [("T", "#2e7d32"), ("W", "#666"), ("R", "#ff5722"), ("▶", "#e53935"), ("f", "#ff0084")]
    tabs = lambda x, y, t: (f'<div class="abs" style="left:{x}px;top:{y}px;width:186px;height:250px;border-radius:16px;background:#2a2a30;'
                            f'padding:10px;font-size:12px;color:#ccc">{t}<div class="sk" style="width:90%;margin-top:14px"></div>'
                            '<div class="sk" style="width:70%"></div><div class="sk" style="width:80%"></div></div>')
    inner = ('<div class="abs" style="left:16px;top:92px;font-size:20px;font-weight:700">Tabs</div>'
             + card(14, 130, "best hiking trails near pune", "Rajmachi is the easiest (15 km, two forts); Sinhagad 2–3 h; Rajgad a full day…", icons, 9)
             + card(212, 130, "cast iron in dishwasher?", "No: the dishwasher strips the seasoning and it rusts. Hand-wash, dry on the hob…", [("L", "#3b5998"), ("S", "#7b1fa2"), ("K", "#f57c00")], 6)
             + card(14, 392, "weather in mumbai", "27°, clear; feels like 29°. Light winds tonight, 31° tomorrow.", [("G", "#4285f4"), ("I", "#d32f2f")], 4)
             + tabs(212, 392, "github.com · Pull requests")
             + note("Each search group's card in Overview shows the answer's first line and its sources' icons, so a past search is answered with 0 taps; tapping an icon opens the group on that page (1 tap). Idea from Edge Journeys.", top=670, left=40, width=330))
    return shell("Idea 3", inner)


def idea4():
    """No blank windows: a source's window shows its site, title and a skeleton at once, from the AI card's data."""
    ux = PX + 2 * GAP + UW
    sk = "".join(f'<div class="sk" style="width:{w}%"></div>' for w in (94, 88, 91, 60, 0, 93, 85, 90, 72))
    loading = (f'<div class="win" style="left:{ux}px;top:{PY + GAP}px;width:{UW}px;height:{U_H}px;background:#1e1e22">'
               '<div class="icon" style="background:#ff5722">R</div>'
               '<div class="txt" style="top:36px;font-size:14px;line-height:18px;font-weight:700;color:#f3f3f5">Rajgad trek: the hardest fort near Pune</div>'
               '<div class="txt" style="top:96px;color:#9a9aa2;font-size:10px">rajgad.org · from the AI\'s card</div>'
               '<div class="txt" style="top:116px;font-size:11.5px;color:#c8c8ce">"…the climb from Gunjavane takes 4–5 hours; the view from Balekilla…"</div>'
               f'<div class="txt" style="top:180px">{sk}</div>'
               f'<div class="abs" style="left:0;right:0;top:0;height:3px;background:linear-gradient(90deg,{C["page"]} 45%,transparent 45%)"></div>'
               f'<div class="frame" style="inset:0;border-color:{C["page"]}"></div></div>')
    inner = (panel() + u0(PX + GAP, PY + GAP, UW, U_H, True) + loading
             + l0_text(ANSWER.format(c1="", c2="", c3="", c4="")) + status_pill(LX + LW / 2 - 95, LY + 6, 190)
             + search_pill(LX + 10, LY + L_H - 58, LW - 20) + l_dots_now()
             + note("While the page loads, its window already shows the site, the title and the quote Google's AI card gave (no extra download), then grey lines. You can start reading at 0 s instead of looking at a blank window.", top=330))
    return shell("Idea 4", inner)


if __name__ == "__main__":
    out = pathlib.Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
    for i, fn in enumerate([idea1, idea2, idea3, idea4], 1):
        (out / f"idea-{i}.html").write_text(fn())
