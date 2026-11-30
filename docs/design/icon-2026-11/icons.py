"""Four launcher icons in the phone's own style: one bold gradient glyph on a white circle.
Each icon is a list of shapes in a 108x108 adaptive-icon viewport (visible circle r=36 at 54,54).
Emits preview SVGs; the same model later emits Android VectorDrawables."""
import math, json, sys

def rrect(x, y, w, h, r):
    return (f"M{x+r},{y} H{x+w-r} A{r},{r} 0 0 1 {x+w},{y+r} V{y+h-r} A{r},{r} 0 0 1 {x+w-r},{y+h} "
            f"H{x+r} A{r},{r} 0 0 1 {x},{y+h-r} V{y+r} A{r},{r} 0 0 1 {x+r},{y} Z")
def circle(cx, cy, r):
    return f"M{cx-r},{cy} A{r},{r} 0 1 1 {cx+r},{cy} A{r},{r} 0 1 1 {cx-r},{cy} Z"
def ellipse(cx, cy, rx, ry):
    return f"M{cx-rx},{cy} A{rx},{ry} 0 1 1 {cx+rx},{cy} A{rx},{ry} 0 1 1 {cx-rx},{cy} Z"
def cookie(cx, cy, R, amp, lobes, n=240):
    pts = []
    for i in range(n):
        t = 2*math.pi*i/n
        r = R + amp*math.cos(lobes*t)
        pts.append((cx + r*math.cos(t), cy + r*math.sin(t)))
    return "M" + " L".join(f"{x:.2f},{y:.2f}" for x, y in pts) + " Z"

def rounded_poly(pts, r):
    n = len(pts); out = []
    for i in range(n):
        p0, p1, p2 = pts[i-1], pts[i], pts[(i+1) % n]
        def toward(a, b, d):
            dx, dy = b[0]-a[0], b[1]-a[1]; L = math.hypot(dx, dy); return (a[0]+dx*d/L, a[1]+dy*d/L)
        a = toward(p1, p0, r); b = toward(p1, p2, r)
        out.append((a, p1, b))
    d = f"M{out[0][0][0]:.2f},{out[0][0][1]:.2f}"
    for i, (a, c, b) in enumerate(out):
        if i: d += f" L{a[0]:.2f},{a[1]:.2f}"
        d += f" Q{c[0]:.2f},{c[1]:.2f} {b[0]:.2f},{b[1]:.2f}"
    return d + " Z"

def lg(x1, y1, x2, y2, c1, c2):
    return {"x1": x1, "y1": y1, "x2": x2, "y2": y2, "stops": [(0, c1), (1, c2)]}

# shape: {"d":..., "fill": "#hex" or gradient dict, "opacity":1, "rotate":(deg,cx,cy) optional, "clip": d optional}
ICONS = {}

# FILES: an amber folder with a page peeking out.
ICONS["files"] = [
    {"d": "M37,34 H48 C50,34 51.5,35 52.6,36.4 L54.4,39 H71 C74.3,39 77,41.7 77,45 V67 C77,70.3 74.3,73 71,73 H37 C33.7,73 31,70.3 31,67 V40 C31,36.7 33.7,34 37,34 Z",
     "fill": lg(31, 34, 77, 73, "#FFA90A", "#E86A00")},
    {"d": rrect(37, 40.5, 34, 24, 3), "fill": "#BFE0FF", "rotate": (-7, 54, 52)},
    {"d": rrect(36, 42.5, 36, 22, 3), "fill": "#FFFFFF"},
    {"d": "M31,53 C31,50.8 32.8,49 35,49 H73 C75.2,49 77,50.8 77,53 V67 C77,70.3 74.3,73 71,73 H37 C33.7,73 31,70.3 31,67 Z",
     "fill": lg(31, 49, 77, 73, "#FFD62E", "#FF9F00")},
]

# GALLERY: a photo print (coral to pink) with white hills and a sun, a lighter print behind it.
front = rrect(33, 37, 42, 37, 9)
ICONS["gallery"] = [
    {"d": rrect(33, 35, 42, 37, 9), "fill": lg(33, 35, 75, 72, "#FFB38F", "#FF7F8E"), "rotate": (-13, 54, 54)},
    {"d": front, "fill": lg(33, 37, 75, 74, "#FF7A2E", "#F5226E")},
    {"d": "M30,78 L30,70 L48,56 L60,53.5 L78,68 L78,78 Z", "fill": "#FFFFFF", "opacity": 0.45, "clip": front},
    {"d": "M30,78 L30,66 L44,53 L56,66 L62,61 L78,74 L78,78 Z", "fill": "#FFFFFF", "opacity": 0.78, "clip": front},
    {"d": circle(64.5, 47, 4.8), "fill": "#FFE45C"},
]

# WEATHER: the family's 12-lobe cookie sun behind a blue cloud.
cl = lg(36, 42, 82, 73, "#6EC6FF", "#1663EE")
ICONS["weather"] = [
    {"d": cookie(43, 45, 12.2, 0.85, 12), "fill": lg(31, 33, 55, 57, "#FFD91A", "#FF8500")},
    {"d": circle(47, 62, 10), "fill": cl},
    {"d": circle(61, 55, 13), "fill": cl},
    {"d": circle(72, 62, 10), "fill": cl},
    {"d": rrect(47, 58, 25, 14, 0.01), "fill": cl},
]

# MUSIC: two beamed notes, violet to pink.
mg = lg(33, 31, 78, 75, "#8B3DFF", "#FF2E86")
ICONS["music"] = [
    {"d": ellipse(41, 67, 7.6, 6.0), "fill": mg, "rotate": (-20, 41, 67)},
    {"d": ellipse(67, 62, 7.6, 6.0), "fill": mg, "rotate": (-20, 67, 62)},
    {"d": rrect(43.6, 40, 4.4, 25, 1.2), "fill": mg},
    {"d": rrect(69.6, 35, 4.4, 25, 1.2), "fill": mg},
    {"d": "M43.6,39.5 C43.6,38.4 44.4,37.5 45.5,37.3 L71.7,31.9 C72.9,31.7 74,32.6 74,33.8 V40.6 C74,41.6 73.3,42.5 72.3,42.7 L45.9,48.1 C44.7,48.3 43.6,47.4 43.6,46.2 Z", "fill": mg},
]

def poly(points):
    return "M" + " L".join(f"{x:.2f},{y:.2f}" for x, y in points) + " Z"
def rot(points, a, cx, cy):
    t = math.radians(a); c, s_ = math.cos(t), math.sin(t)
    return [(cx + (x-cx)*c - (y-cy)*s_, cy + (x-cx)*s_ + (y-cy)*c) for x, y in points]
def rrect_pts(x, y, w, h, r, n=10):
    pts = []
    for cx, cy, a0 in [(x+w-r, y+r, -90), (x+w-r, y+h-r, 0), (x+r, y+h-r, 90), (x+r, y+r, 180)]:
        for i in range(n+1):
            t = math.radians(a0 + 90*i/n); pts.append((cx + r*math.cos(t), cy + r*math.sin(t)))
    return pts
def ellipse_pts(cx, cy, rx, ry, n=48):
    return [(cx + rx*math.cos(2*math.pi*i/n), cy + ry*math.sin(2*math.pi*i/n)) for i in range(n)]

SHADOW = {
    "files": ICONS["files"][0]["d"],
    "gallery": poly(rot(rrect_pts(33, 35, 42, 37, 9), -13, 54, 54)) + " " + rrect(33, 37, 42, 37, 9),
    "weather": ICONS["weather"][0]["d"] + " " + " ".join(sh["d"] for sh in ICONS["weather"][1:]),
    "video": rrect(30, 32.5, 48, 43, 9),
    "music": poly(rot(ellipse_pts(41, 67, 7.6, 6.0), -20, 41, 67)) + " " + poly(rot(ellipse_pts(67, 62, 7.6, 6.0), -20, 67, 62))
             + " " + " ".join(sh["d"] for sh in ICONS["music"][2:]),
}
SHADOW_TINT = {"files": "#B35200", "gallery": "#B0124E", "weather": "#0B3FA8", "music": "#5A1AB8", "video": "#05634A"}
SHADOW_ALPHA = 0.22
SHADOW_DY = 1.6
SCALE = 1.07

# VIDEO: a film frame with sprocket holes and a white play triangle (Iwan's pick, "Film frame";
# a bare triangle read as the Play Store, and a plain disc did not say "movie").
FRAME = rrect(30, 32.5, 48, 43, 9)
HOLES = " ".join(rrect(x, y, 5.2, 4.4, 1.3) for x in (35.4, 45.6, 55.8, 66) for y in (36.4, 67.2))
PLAY = rounded_poly([(48.5, 45.5), (48.5, 62.5), (63.0, 54.0)], 2.8)
ICONS["video"] = [
    {"d": FRAME, "fill": lg(31, 33, 77, 75, "#19D3C5", "#0A8F6A")},
    {"d": HOLES, "fill": "#FFFFFF"},
    {"d": PLAY, "fill": "#FFFFFF"},
]

# Centre each glyph's visual box on (54,54): offsets measured from the drawings above.
OFFSET = {"files": (0, 0.5), "gallery": (0, -0.5), "weather": (-2.5, 1.5), "music": (0, 0.5), "video": (0, 0)}

def svg(name, preview=True, size=None):
    shapes = ICONS[name]; dx, dy = OFFSET[name]
    defs = []; body = []
    for i, s in enumerate(shapes):
        fill = s["fill"]
        if isinstance(fill, dict):
            gid = f"g{i}"
            stops = "".join(f'<stop offset="{o}" stop-color="{c}"/>' for o, c in fill["stops"])
            defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{fill["x1"]}" y1="{fill["y1"]}" x2="{fill["x2"]}" y2="{fill["y2"]}">{stops}</linearGradient>')
            fill = f"url(#{gid})"
        attrs = f'd="{s["d"]}" fill="{fill}"'
        if s.get("opacity", 1) != 1: attrs += f' fill-opacity="{s["opacity"]}"'
        if "clip" in s:
            defs.append(f'<clipPath id="c{i}"><path d="{s["clip"]}"/></clipPath>')
            attrs += f' clip-path="url(#c{i})"'
        el = f"<path {attrs}/>"
        if "rotate" in s:
            a, cx, cy = s["rotate"]; el = f'<g transform="rotate({a} {cx} {cy})">{el}</g>'
        body.append(el)
    vb = "18 18 72 72" if preview else "0 0 108 108"
    size_attr = f' width="{size}" height="{size}"' if size else ""
    bg = ('<clipPath id="mask"><circle cx="54" cy="54" r="36"/></clipPath>'
          if preview else "")
    defs_s = "<defs>" + bg + "".join(defs) + "</defs>"
    shadow = (f'<path d="{SHADOW[name]}" fill="{SHADOW_TINT[name]}" fill-opacity="{SHADOW_ALPHA}" '
              f'transform="translate(0 {SHADOW_DY})"/>')
    inner = (f'<g transform="translate(54 54) scale({SCALE}) translate(-54 -54) translate({dx} {dy})">'
             + shadow + "".join(body) + "</g>")
    if preview:
        inner = f'<g clip-path="url(#mask)"><rect x="0" y="0" width="108" height="108" fill="#FFFFFF"/>{inner}</g>'
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{vb}"{size_attr}>{defs_s}{inner}</svg>'

if __name__ == "__main__":
    out = sys.argv[1]
    for n in ICONS:
        open(f"{out}/{n}.svg", "w").write(svg(n))

# ---------------------------------------------------------------- Android VectorDrawables
MONO = {
    # (path, alpha, fillType, rotate) in the glyph's own coordinates; the system tints this layer
    "files": [(ICONS["files"][0]["d"], 0.55, "nonZero", None), (ICONS["files"][3]["d"], 1.0, "nonZero", None)],
    "gallery": [(rrect(33, 37, 42, 37, 9) + " " + poly([(37, 70), (46, 58), (53, 65), (60, 58), (71, 70)]) + " " + circle(64.5, 47, 4.8),
                 1.0, "evenOdd", None)],
    "weather": [(ICONS["weather"][0]["d"], 0.55, "nonZero", None),
                (" ".join(sh["d"] for sh in ICONS["weather"][1:]), 1.0, "nonZero", None)],
    "music": [(SHADOW["music"], 1.0, "nonZero", None)],
    "video": [(FRAME + " " + HOLES + " " + PLAY, 1.0, "evenOdd", None)],
}

def _argb(hex6, alpha=1.0):
    return "#%02X%s" % (round(alpha * 255), hex6.lstrip("#").upper())

def _open_groups(name, ind):
    dx, dy = OFFSET[name]
    return [f'{ind}<group android:pivotX="54" android:pivotY="54" android:scaleX="{SCALE}" android:scaleY="{SCALE}">',
            f'{ind}    <group android:translateX="{dx}" android:translateY="{dy}">']

def _vector(lines):
    return ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<!-- Generated by docs/design/icon-2026-11/icons.py in files-android; edit the script, not this file. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:aapt="http://schemas.android.com/aapt"\n'
            '    android:width="108dp"\n    android:height="108dp"\n'
            '    android:viewportWidth="108"\n    android:viewportHeight="108">\n' + "\n".join(lines) + "\n</vector>\n")

def vd_foreground(name):
    I = "        "
    out = _open_groups(name, "    ")
    out += [f'{I}<group android:translateY="{SHADOW_DY}">',
            f'{I}    <path android:fillColor="{_argb(SHADOW_TINT[name], SHADOW_ALPHA)}"',
            f'{I}        android:pathData="{SHADOW[name]}" />',
            f'{I}</group>']
    for s in ICONS[name]:
        ind = I; pre = []; post = []
        if "rotate" in s:
            a, cx, cy = s["rotate"]
            pre.append(f'{ind}<group android:rotation="{a}" android:pivotX="{cx}" android:pivotY="{cy}">'); post.insert(0, f'{ind}</group>'); ind += "    "
        if "clip" in s:
            pre.append(f'{ind}<group>'); pre.append(f'{ind}    <clip-path android:pathData="{s["clip"]}" />'); post.insert(0, f'{ind}</group>'); ind += "    "
        fill = s["fill"]; alpha = s.get("opacity", 1)
        if isinstance(fill, dict):
            g = fill
            body = [f'{ind}<path android:pathData="{s["d"]}"' + (f' android:fillAlpha="{alpha}"' if alpha != 1 else "") + '>',
                    f'{ind}    <aapt:attr name="android:fillColor">',
                    f'{ind}        <gradient android:type="linear" android:startX="{g["x1"]}" android:startY="{g["y1"]}" android:endX="{g["x2"]}" android:endY="{g["y2"]}">']
            body += [f'{ind}            <item android:offset="{o}" android:color="{_argb(c)}" />' for o, c in g["stops"]]
            body += [f'{ind}        </gradient>', f'{ind}    </aapt:attr>', f'{ind}</path>']
        else:
            body = [f'{ind}<path android:fillColor="{_argb(fill)}"' + (f' android:fillAlpha="{alpha}"' if alpha != 1 else ""),
                    f'{ind}    android:pathData="{s["d"]}" />']
        out += pre + body + post
    out += ["        </group>", "    </group>"]
    return _vector(out)

def vd_monochrome(name):
    out = _open_groups(name, "    ")
    for d, a, ft, _ in MONO[name]:
        out += [f'        <path android:fillColor="#FFFFFFFF"' + (f' android:fillAlpha="{a}"' if a != 1 else "") + f' android:fillType="{ft}"',
                f'            android:pathData="{d}" />']
    out += ["        </group>", "    </group>"]
    return _vector(out)

def vd_background():
    return _vector(['    <path android:fillColor="#FFFFFFFF" android:pathData="M0,0 H108 V108 H0 Z" />'])

def emit_android(root):
    import os
    for n in ICONS:
        d = os.path.join(root, n); os.makedirs(d, exist_ok=True)
        open(os.path.join(d, "ic_launcher_foreground.xml"), "w").write(vd_foreground(n))
        open(os.path.join(d, "ic_launcher_monochrome.xml"), "w").write(vd_monochrome(n))
        open(os.path.join(d, "ic_launcher_background.xml"), "w").write(vd_background())
        open(os.path.join(d, "preview.svg"), "w").write(svg(n))

def svg_monochrome(name):
    dx, dy = OFFSET[name]
    body = "".join(f'<path d="{d}" fill="#1B1B1B" fill-opacity="{a}" fill-rule="{"evenodd" if ft == "evenOdd" else "nonzero"}"/>' for d, a, ft, _ in MONO[name])
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72"><defs><clipPath id="m"><circle cx="54" cy="54" r="36"/></clipPath></defs>'
            f'<g clip-path="url(#m)"><rect width="108" height="108" fill="#DCE7D9"/>'
            f'<g transform="translate(54 54) scale({SCALE}) translate(-54 -54) translate({dx} {dy})">{body}</g></g></svg>')

if __name__ == "__main__" and len(sys.argv) > 2 and sys.argv[2] == "android":
    emit_android(sys.argv[1])
    for n in ICONS:
        open(f"{sys.argv[1]}/{n}/monochrome-preview.svg", "w").write(svg_monochrome(n))
