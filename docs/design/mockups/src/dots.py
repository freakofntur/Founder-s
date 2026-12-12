#!/usr/bin/env python3
"""Draws the Group view dots options as phone mock-ups (412x915 dp, HTML for domshot).

Usage: python3 dots.py OUTDIR   -> OUTDIR/dots-<name>.html for each option.
Render: domshot dots-<name>.html 824 1830 dots-<name>.png (drawn at 2x).
"""
import sys, pathlib

W, H = 412, 915
PANEL = dict(x=8, y=84, w=396, h=800)
GAP = 4
U_H = 380
UW = (PANEL["w"] - 3 * GAP) // 2  # 192
L_Y = GAP + U_H + GAP
L_H = PANEL["h"] - L_Y - GAP

C = dict(page="#ff9800", u0="#4caf50", pic="#42a5f5", vid="#ec407a", ai="#fdd835")
LIT, DIM, PILL = "#f2f2f4", "rgba(255,255,255,.38)", "rgba(10,10,14,.72)"

CSS = """
*{box-sizing:border-box;margin:0;padding:0}
html,body{background:#0b0b0e}
body{zoom:2;width:412px;height:915px;overflow:hidden;font-family:-apple-system,'Helvetica Neue',Roboto,sans-serif;color:#e8e8ea}
.abs{position:absolute}
.phone{position:relative;width:412px;height:915px;background:#141417;overflow:hidden}
.status{height:28px;padding:6px 20px;font-size:13px;font-weight:600;display:flex;justify-content:space-between}
.tray{height:48px;display:flex;justify-content:space-around;align-items:center;opacity:.45}
.tray i{width:20px;height:16px;border:2px solid #bbb;border-radius:4px;display:block}
.panel{position:absolute;background:#222227;border-radius:22px;overflow:hidden}
.win{position:absolute;border-radius:14px;overflow:hidden;background:#1b1b1f}
.frame{position:absolute;border-radius:14px;border:2px solid;pointer-events:none}
.icon{position:absolute;left:8px;top:8px;width:20px;height:20px;border-radius:50%;font-size:11px;font-weight:700;
 display:flex;align-items:center;justify-content:center;color:#fff}
.txt{position:absolute;left:12px;right:12px;font-size:11.5px;line-height:15px;color:#d6d6da}
.bar{height:6px;border-radius:3px;background:#3a3a41;margin:6px 0}
.pill{position:absolute;background:PILLCOL;border-radius:99px;display:flex;align-items:center;justify-content:center}
.dot{border-radius:50%;flex:none}
.note{position:absolute;font-size:10.5px;line-height:13px;color:#111;background:#ffe066;border-radius:8px;padding:4px 7px;
 box-shadow:0 2px 6px rgba(0,0,0,.5);font-weight:600}
.badge{position:absolute;left:186px;top:4px;font-size:13px;font-weight:800;color:#fff;background:#2B50E0;border-radius:8px;padding:3px 9px}
""".replace("PILLCOL", PILL)


def dots_pill(x, y, n, lit, vertical=False, size=6, gap=5, sizes=None):
    """A dark pill of dots; lit is a set of indexes. sizes overrides each dot's diameter."""
    d = "".join(
        f'<i class="dot" style="width:{(sizes or [size]*n)[i]}px;height:{(sizes or [size]*n)[i]}px;'
        f'background:{LIT if i in lit else DIM};margin:{gap/2}px"></i>' for i in range(n))
    pad = 4
    flex = "column" if vertical else "row"
    return f'<div class="pill" style="left:{x}px;top:{y}px;flex-direction:{flex};padding:{pad}px">{d}</div>'


def landscape():
    return """<svg viewBox="0 0 100 100" preserveAspectRatio="none" style="position:absolute;inset:0;width:100%;height:100%">
<defs><linearGradient id="s" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#f4a261"/><stop offset=".55" stop-color="#e9c46a"/>
<stop offset="1" stop-color="#8ab17d"/></linearGradient></defs>
<rect width="100" height="100" fill="url(#s)"/><circle cx="72" cy="34" r="9" fill="#fff3c4" opacity=".9"/>
<path d="M0 70 L18 44 L30 58 L46 30 L64 60 L78 46 L100 66 L100 100 L0 100Z" fill="#4a6b52"/>
<path d="M0 82 L22 66 L44 78 L70 64 L100 80 L100 100 L0 100Z" fill="#2f4a3a"/></svg>"""


def video():
    return """<div class="abs" style="inset:0;background:linear-gradient(160deg,#355c7d,#6c5b7b 60%,#c06c84)"></div>
<svg viewBox="0 0 100 100" preserveAspectRatio="none" class="abs" style="inset:0;width:100%;height:100%">
<path d="M0 75 L25 50 L45 68 L70 40 L100 70 L100 100 L0 100Z" fill="#203040" opacity=".7"/></svg>
<div class="abs" style="left:50%;top:38%;transform:translate(-50%,-50%);width:38px;height:28px;border-radius:8px;background:#e53935;
display:flex;align-items:center;justify-content:center"><i style="border-left:11px solid #fff;border-top:7px solid transparent;border-bottom:7px solid transparent"></i></div>
<div class="abs" style="left:0;right:0;bottom:0;padding:6px 8px 22px;background:rgba(0,0,0,.65);font-size:11px;font-weight:600;line-height:14px">
Rajmachi Fort Trek from Lonavala | Full Guide</div>"""


def u0(x, y, w, h, vertical_dots, top_dots=False):
    """U0's frame: pictures above, videos below."""
    inner = (h - 6 * 2 - GAP) // 2
    iw = w - 12
    out = [f'<div class="win" style="left:{x}px;top:{y}px;width:{w}px;height:{h}px;background:#1d2a20">']
    for k, (ty, col, body, n, lit) in enumerate([(6, C["pic"], landscape(), 6, 1), (6 + inner + GAP, C["vid"], video(), 5, 1)]):
        out.append(f'<div class="win" style="left:6px;top:{ty}px;width:{iw}px;height:{inner}px">{body}'
                   f'<div class="icon" style="background:{"#ff0084" if k == 0 else "#e53935"}">{"f" if k == 0 else "▶"}</div>'
                   f'<div class="frame" style="inset:0;border-color:{col}"></div>')
        if vertical_dots:
            out.append(dots_pill(iw - 18, inner / 2 - (n * 9 + 8) / 2, n, {lit}, vertical=True, size=5, gap=4))
        if top_dots:
            out.append(dots_pill(iw / 2 - (n * 10 + 8) / 2, 6, n, {lit}, size=5, gap=5))
        out.append('</div>')
    out.append(f'<div class="frame" style="inset:0;border-color:{C["u0"]}"></div></div>')
    return "".join(out)


def u1(x, y, w, h):
    bars = "".join(f'<div class="bar" style="width:{p}%"></div>' for p in (96, 88, 92, 70, 0, 94, 90, 84, 92, 60, 0, 91, 86, 93, 75))
    return f"""<div class="win" style="left:{x}px;top:{y}px;width:{w}px;height:{h}px;background:#1e1e22">
<div class="icon" style="background:#2e7d32">T</div>
<div class="txt" style="top:36px;font-size:14px;line-height:18px;font-weight:700;color:#f3f3f5">Rajmachi trek from Lonavala: route, time and tips</div>
<div class="txt" style="top:96px;color:#9a9aa2;font-size:10px">trekkers.in · 6 min read</div>
<div class="txt" style="top:116px">The easiest of Pune's monsoon treks starts at Lonavala station. Allow 3–4 hours each way along the old
cart road; the forts sit above Udhewadi village.</div>
<div class="txt" style="top:196px">{bars}</div>
<div class="frame" style="inset:0;border-color:{C["page"]}"></div></div>"""


def l0(x, y, w, h):
    return f"""<div class="win" style="left:{x}px;top:{y}px;width:{w}px;height:{h}px;background:#1c1c20">
<div class="icon" style="background:#fff;color:#4285f4">G</div>
<div class="txt" style="top:40px;font-size:13px;line-height:19px">
Pune has short, steep treks on all sides. The best-loved for most walkers:<br><br>
<b>• Rajmachi</b> (Lonavala): easy, 15 km, two forts, best in the monsoon.<br>
<b>• Sinhagad</b>: 2–3 h up from Atkarwadi; busy at weekends.<br>
<b>• Rajgad</b>: hard, a full day; the view from Balekilla.<br>
<b>• Tikona</b>: short and steep, good for beginners.<br>
<b>• Lohagad–Visapur</b>: a gentle pair from Malavli.</div>
<div class="frame" style="inset:0;border-color:{C["ai"]}"></div></div>"""


def status_pill(x, y, w):
    return (f'<div class="pill" style="left:{x}px;top:{y}px;width:{w}px;height:20px;font-size:10px;color:#cfcfd4">'
            'Reading Google\'s AI answer… 7 sources</div>')


def search_pill(x, y, w):
    return (f'<div class="abs" style="left:{x}px;top:{y}px;width:{w}px;height:48px;border-radius:24px;background:rgba(28,28,32,.94);'
            'border:1.5px solid #77777f;padding:14px 18px;font-size:15px">best hiking trails near pune</div>')


def phone(name, label, u0_vertical=True, u0_top=False, overlay=""):
    px, py = PANEL["x"], PANEL["y"]
    lx, ly = px + GAP, py + L_Y
    body = [
        '<div class="phone"><div class="status"><span>11:05</span><span>▾ ▮</span></div>',
        '<div class="tray"><i></i><i></i><i></i><i></i></div>',
        f'<div class="panel" style="left:{px}px;top:{py}px;width:{PANEL["w"]}px;height:{PANEL["h"]}px"></div>',
        u0(px + GAP, py + GAP, UW, U_H, u0_vertical, u0_top),
        u1(px + 2 * GAP + UW, py + GAP, UW, U_H),
        l0(lx, ly, PANEL["w"] - 2 * GAP, L_H),
        status_pill(lx + (PANEL["w"] - 2 * GAP) / 2 - 95, ly + 6, 190),
        search_pill(lx + 10, ly + L_H - 58, PANEL["w"] - 2 * GAP - 20),
        overlay,
        f'<div class="badge">{label}</div>' if label else "",
        '</div>']
    return f'<!doctype html><html><head><meta charset="utf-8"><style>{CSS}</style></head><body>{"".join(body)}</body></html>'


# Geometry shortcuts (page coordinates)
PX, PY = PANEL["x"], PANEL["y"]
U_BOTTOM = PY + GAP + U_H
LX, LY, LW = PX + GAP, PY + L_Y, PANEL["w"] - 2 * GAP
L_DOTS_Y = LY + L_H - 58 - 22  # just above the search box
U_ROW = 10   # U-1, U0, U1..U8
U_LIT = {1, 2}  # U0 and U1 on screen
L_ROW = 6


def l_dots_now():
    return dots_pill(LX + LW / 2 - (L_ROW * 11 + 8) / 2, L_DOTS_Y, L_ROW, {0})


def opt_now():
    ov = dots_pill(PX + GAP + 2 * UW + GAP - (U_ROW * 11 + 8) - 8, PY + 12, U_ROW, U_LIT) + l_dots_now()
    ov += '<div class="note" style="left:214px;top:330px;width:180px">3 dot sets in the top half; U row dots sit on U1 while U0\'s sit on its right edge</div>'
    return phone("now", "Now", overlay=ov)


def opt_a():
    w = U_ROW * 11 + 8
    ov = dots_pill(PX + GAP + UW / 2 - w / 2, U_BOTTOM - 22, U_ROW, U_LIT) + l_dots_now()
    return phone("a", "A", u0_vertical=False, u0_top=True, overlay=ov)


def l_shape(cx, cy, n_left, n_right, lit, step=14):
    """Upside-down L: corner at (cx, cy); n_left dots go down, n_right go right. lit = list of positions:
    0 = corner, -k = k-th dot down, +k = k-th dot right. A light mark covers the lit ones."""
    pts = {0: (cx, cy)}
    for k in range(1, n_left + 1):
        pts[-k] = (cx, cy + k * step)
    for k in range(1, n_right + 1):
        pts[k] = (cx + k * step, cy)
    end_down = pts[-n_left] if n_left else (cx, cy)
    end_right = pts[n_right] if n_right else (cx, cy)
    track = f"M{end_down[0]} {end_down[1]} L{cx} {cy} L{end_right[0]} {end_right[1]}"
    lo, hi = min(lit), max(lit)
    seg = [pts[k] for k in range(lo, hi + 1)]
    mark = "M" + " L".join(f"{x} {y}" for x, y in seg) if len(seg) > 1 else f"M{seg[0][0]} {seg[0][1]} L{seg[0][0]+.01} {seg[0][1]}"
    dots = "".join(f'<circle cx="{x}" cy="{y}" r="{4 if k == 0 else 3.2}" fill="{"#141417" if k in lit else DIM}"/>'
                   for k, (x, y) in pts.items())
    return (f'<svg class="abs" style="left:0;top:0" width="{W}" height="{H}" viewBox="0 0 {W} {H}">'
            f'<path d="{track}" stroke="{PILL}" stroke-width="18" stroke-linecap="round" stroke-linejoin="round" fill="none"/>'
            f'<path d="{mark}" stroke="#f2f2f4" stroke-width="12" stroke-linecap="round" stroke-linejoin="round" fill="none"/>'
            f'{dots}</svg>')


def opt_b():
    # U row: corner = U1 (where a search opens); down = U0, U-1; right = U2..U8. On screen: U0, U1.
    ov = l_shape(PX + 13, PY + 13, 2, 7, [-1, 0])
    # L row: corner = L0; down = L-1 (kept free); right = L1..L5. On screen: L0.
    ov += l_shape(LX + 9, LY + 9, 0, 5, [0])
    ov += '<div class="note" style="left:214px;top:330px;width:180px">corner = U1, where a search opens · down = U0, U-1 · along = U2…U8 · white mark = on screen</div>'
    return phone("b", "B", overlay=ov)


def opt_c():
    # Scrub line: one thin segmented line per row; drag along it to jump; a bubble names the page under the thumb.
    def track(x, y, w, n, lit, vertical=False, t=4):
        seg = (w - (n - 1) * 2) / n
        parts = []
        for i in range(n):
            col = LIT if i in lit else "rgba(255,255,255,.30)"
            if vertical:
                parts.append(f'<i class="abs" style="left:3px;top:{3 + i*(seg+2)}px;width:{t}px;height:{seg}px;border-radius:2px;background:{col}"></i>')
            else:
                parts.append(f'<i class="abs" style="top:3px;left:{3 + i*(seg+2)}px;height:{t}px;width:{seg}px;border-radius:2px;background:{col}"></i>')
        ww, hh = (t + 6, w + 6) if vertical else (w + 6, t + 6)
        return f'<div class="abs" style="left:{x}px;top:{y}px;width:{ww}px;height:{hh}px;border-radius:6px;background:{PILL}">{"".join(parts)}</div>'
    inner = (U_H - 12 - GAP) // 2
    ux = PX + GAP
    ov = track(ux + 14, PY + GAP + 2, 2 * UW + GAP - 28, U_ROW, U_LIT)
    for k, n in enumerate((6, 5)):
        top = PY + GAP + 6 + k * (inner + GAP)
        ov += track(ux + 6 + UW - 12 - 14, top + 30, inner - 60, n, {1}, vertical=True, t=3)
    ov += track(LX + LW / 2 - 60, L_DOTS_Y + 4, 120, L_ROW, {0})
    ov += '<div class="note" style="left:214px;top:330px;width:180px">drag along a line: a bubble names the page; let go = jump there</div>'
    ov += (f'<div class="pill" style="left:{PX + 196}px;top:{PY + 22}px;height:22px;padding:0 10px;font-size:11px;'
           f'background:#f2f2f4;color:#111;font-weight:600">U5 · rajgad.org</div>')
    return phone("c", "C", u0_vertical=False, overlay=ov)


def opt_d():
    # Capped dots: at most 5 per row, the outer ones shrink to say "more this way" (Instagram, Material carousels).
    sizes = [4, 6, 7, 7, 5]
    w = 5 * 10 + 8
    ov = dots_pill(PX + GAP + 2 * UW + GAP - w - 8, PY + 12, 5, {1, 2}, sizes=sizes, gap=4)
    inner = (U_H - 12 - GAP) // 2
    for k in range(2):
        top = PY + GAP + 6 + k * (inner + GAP)
        ov += dots_pill(PX + GAP + 6 + UW - 12 - 18, top + inner / 2 - 30, 5, {1}, vertical=True, sizes=[6, 7, 6, 5, 4], gap=4)
    ov += dots_pill(LX + LW / 2 - 30, L_DOTS_Y, 5, {0}, sizes=[7, 6, 6, 5, 4], gap=4)
    ov += '<div class="note" style="left:214px;top:330px;width:180px">never more than 5 dots; small end dots = more pages that way</div>'
    return phone("d", "D", u0_vertical=False, overlay=ov)


def opt_e():
    # Dots that grow into a strip of site icons while the thumb rests on them (Safari tab bar, Arc, Chrome tab strip).
    icons = [("G", "#fff", "#4285f4"), ("▦", C["u0"], "#fff"), ("T", "#2e7d32", "#fff"), ("W", "#eee", "#111"), ("I", "#d32f2f", "#fff"),
             ("M", "#6a1b9a", "#fff"), ("R", "#ff5722", "#fff"), ("Q", "#b71c1c", "#fff"), ("H", "#0277bd", "#fff"), ("+", "#555", "#fff")]
    cells = []
    for i, (ch, bg, fg) in enumerate(icons):
        ring = f"box-shadow:0 0 0 2px {LIT};" if i in U_LIT else ""
        big = "transform:scale(1.35);margin:0 7px;" if i == 6 else ""
        cells.append(f'<i class="dot" style="width:24px;height:24px;margin:0 3px;background:{bg};color:{fg};font-style:normal;'
                     f'font-size:12px;font-weight:700;display:flex;align-items:center;justify-content:center;{ring}{big}">{ch}</i>')
    strip = (f'<div class="pill" style="left:{PX + 10}px;top:{PY + 10}px;width:{PANEL["w"] - 20}px;height:40px;padding:0 6px;'
             f'background:rgba(10,10,14,.9)">{"".join(cells)}</div>')
    bubble = (f'<div class="pill" style="left:{PX + 196}px;top:{PY + 56}px;height:24px;padding:0 10px;font-size:11px;'
              f'background:#f2f2f4;color:#111;font-weight:600">U5 · rajgad.org</div>')
    thumb = f'<div class="abs" style="left:{PX + 236}px;top:{PY + 22}px;width:44px;height:44px;border-radius:50%;background:rgba(255,255,255,.22);border:2px solid rgba(255,255,255,.5)"></div>'
    inner = (U_H - 12 - GAP) // 2
    ov = strip + thumb + bubble
    ov += l_dots_now()
    ov += '<div class="note" style="left:214px;top:330px;width:180px">at rest: today\'s small dots. Thumb on them: site icons; slide, let go = jump</div>'
    return phone("e", "E", overlay=ov)


if __name__ == "__main__":
    out = pathlib.Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    for name, fn in [("now", opt_now), ("a", opt_a), ("b", opt_b), ("c", opt_c), ("d", opt_d), ("e", opt_e)]:
        (out / f"dots-{name}.html").write_text(fn())
        print(name)
