"""Procedural sprite generator for Partition Shield (Mindustry mod).

Run:  python tools/gen_sprites.py
Writes PNGs into ../sprites/blocks and ../sprites/items.

v3: all blocks are redrawn in a clean, vanilla-like Mindustry style:
neutral steel-grey hulls, soft bevels, dark outlines, corner screws and
compact colour accents (cyan for shield equipment, ice blue for cooling,
amber for relay links, tier accents for shield projectors).
All sprites are drawn at 4x supersampling and downsampled with LANCZOS.
"""
import math
import os
from PIL import Image, ImageDraw, ImageFilter

SS = 4
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, ".."))
BLOCKS = os.path.join(ROOT, "sprites", "blocks")
ITEMS = os.path.join(ROOT, "sprites", "items")
os.makedirs(BLOCKS, exist_ok=True)
os.makedirs(ITEMS, exist_ok=True)

# ---- vanilla-like steel palette ----
OUTLINE = (36, 41, 48, 255)
HULL_D = (58, 64, 73, 255)
HULL = (88, 96, 108, 255)
HULL_M = (108, 118, 132, 255)
HULL_L = (134, 145, 160, 255)
HULL_HI = (176, 188, 202, 255)
HULL_TOP = (150, 161, 176, 255)
SHADOW = (20, 24, 30, 210)
DARK = (29, 34, 41, 255)

# accents
CYAN = (95, 208, 255, 255)
CYAN_L = (190, 240, 255, 255)
CYAN_D = (48, 128, 176, 255)
ICE = (150, 225, 245, 255)
BLUE = (92, 158, 255, 255)
BLUE_L = (190, 222, 255, 255)
GOLD = (255, 205, 105, 255)
GOLD_L = (255, 242, 196, 255)
AMBER = (255, 190, 96, 255)
WHITE = (255, 255, 255, 255)


def rgba(c, a=None):
    if a is None:
        return c
    return (c[0], c[1], c[2], int(a))


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(len(a)))


def lerp_col(a, b, t):
    a4 = a if len(a) == 4 else (a[0], a[1], a[2], 255)
    b4 = b if len(b) == 4 else (b[0], b[1], b[2], 255)
    return (int(round(a4[0] + (b4[0] - a4[0]) * t)),
            int(round(a4[1] + (b4[1] - a4[1]) * t)),
            int(round(a4[2] + (b4[2] - a4[2]) * t)),
            int(round(a4[3] + (b4[3] - a4[3]) * t)))


class Cv:
    def __init__(self, size):
        self.size = size
        self.img = Image.new("RGBA", (size * SS, size * SS), (0, 0, 0, 0))
        self.d = ImageDraw.Draw(self.img, "RGBA")

    def _s(self, *v):
        return [x * SS for x in v]

    def rrect(self, box, rad, fill=None, outline=None, width=1):
        self.d.rounded_rectangle(self._s(*box), radius=rad * SS, fill=fill, outline=outline,
                                 width=max(1, int(round(width * SS))))

    def rect(self, box, fill=None, outline=None, width=1):
        self.d.rectangle(self._s(*box), fill=fill, outline=outline, width=max(1, int(round(width * SS))))

    def circle(self, cx, cy, r, fill=None, outline=None, width=1):
        self.d.ellipse(self._s(cx - r, cy - r, cx + r, cy + r), fill=fill, outline=outline,
                       width=max(1, int(round(width * SS))))

    def ellipse(self, box, fill=None, outline=None, width=1):
        self.d.ellipse(self._s(*box), fill=fill, outline=outline, width=max(1, int(round(width * SS))))

    def line(self, pts, fill, width=1):
        flat = []
        for x, y in pts:
            flat += [x * SS, y * SS]
        self.d.line(flat, fill=fill, width=max(1, int(round(width * SS))), joint="curve")

    def poly(self, pts, fill=None, outline=None, width=1):
        flat = []
        for x, y in pts:
            flat += [x * SS, y * SS]
        if fill is not None:
            self.d.polygon(flat, fill=fill)
        if outline is not None:
            self.d.line(flat + [flat[0], flat[1]], fill=outline, width=max(1, int(round(width * SS))),
                        joint="curve")

    def arc(self, box, start, end, fill, width=1):
        self.d.arc(self._s(*box), start=start, end=end, fill=fill, width=max(1, int(round(width * SS))))

    def gradient_circle(self, cx, cy, r, c_in, c_out, steps=None):
        steps = steps or max(8, int(r * 2))
        for i in range(steps, 0, -1):
            t = i / steps
            self.circle(cx, cy, r * t, lerp_col(c_in, c_out, t))

    def save(self, name, folder=BLOCKS, blur=0.0):
        out = self.img.resize((self.size, self.size), Image.LANCZOS)
        if blur > 0:
            out = out.filter(ImageFilter.GaussianBlur(blur))
        out.save(os.path.join(folder, name + ".png"))

    def save_rect(self, name, w, h, folder=BLOCKS, blur=0.0):
        out = self.img.resize((w, h), Image.LANCZOS)
        if blur > 0:
            out = out.filter(ImageFilter.GaussianBlur(blur))
        out.save(os.path.join(folder, name + ".png"))


def polar(cx, cy, r, deg):
    a = math.radians(deg)
    return cx + math.cos(a) * r, cy + math.sin(a) * r


def hexagon(cx, cy, r, rot=0.0):
    return [polar(cx, cy, r, rot + 60 * i) for i in range(6)]


def rounded_rect_pts(x0, y0, x1, y1, r, n=4):
    pts = []
    for (cx, cy, a0) in ((x1 - r, y0 + r, -90), (x1 - r, y1 - r, 0), (x0 + r, y1 - r, 90), (x0 + r, y0 + r, 180)):
        for i in range(n + 1):
            a = math.radians(a0 + 90.0 * i / n)
            pts.append((cx + math.cos(a) * r, cy + math.sin(a) * r))
    return pts


def plate(cv, size, inset=3.0, rad=None, face=HULL, edge=OUTLINE, edge_w=2.0, bevel=True, screws=True):
    """Vanilla-style steel plate: dark outline, mid bevel, lighter face and top-left glint."""
    rad = rad if rad is not None else size * 0.14
    x0, y0, x1, y1 = inset, inset, size - inset, size - inset
    # soft drop shadow lip
    cv.rrect((x0 + size * 0.012, y0 + size * 0.022, x1 + size * 0.012, y1 + size * 0.022),
             rad, fill=SHADOW)
    # outer dark silhouette
    cv.rrect((x0, y0, x1, y1), rad, fill=edge)
    # body
    b = max(1.2, size * 0.026)
    cv.rrect((x0 + b, y0 + b, x1 - b, y1 - b), max(1.0, rad - b * 0.7), fill=face)
    if bevel:
        # top-left highlight band and bottom-right shade band
        hl = lerp_col(face, HULL_HI, 0.55)
        sh = lerp_col(face, DARK, 0.42)
        hb = max(0.8, size * 0.014)
        # full inner darker frame then inner face shifted gives a crisp 1px bevel
        cv.rrect((x0 + b * 2.4, y0 + b * 2.4, x1 - b * 2.4, y1 - b * 2.4),
                 max(1.0, rad - b * 1.6), outline=rgba(sh, 170), width=hb)
        cv.line([(x0 + rad * 0.7, y0 + b * 1.35), (x1 - rad * 0.7, y0 + b * 1.35)], fill=rgba(hl, 190), width=hb)
        cv.line([(x0 + rad * 0.7, y1 - b * 1.35), (x1 - rad * 0.7, y1 - b * 1.35)], fill=rgba(sh, 160), width=hb)
    if screws:
        s = max(1.3, size * 0.045)
        off = max(3.2, size * 0.085)
        for (sx, sy) in ((1, 1), (-1, 1), (1, -1), (-1, -1)):
            bx = x0 + off if sx > 0 else x1 - off
            by = y0 + off if sy > 0 else y1 - off
            cv.circle(bx, by, s, fill=rgba(DARK, 230))
            cv.circle(bx - s * 0.18, by - s * 0.18, s * 0.45, fill=HULL_L)


def recess(cv, box, rad, fill=DARK, outline=OUTLINE, width=None, inner_hi=True):
    """Recessed well: dark hollow with a lighter lower lip."""
    x0, y0, x1, y1 = box
    w = width if width is not None else max(1.0, (x1 - x0) * 0.018)
    cv.rrect(box, rad, fill=fill, outline=outline, width=w)
    if inner_hi:
        cv.rrect((x0 + w * 1.4, y0 + w * 1.4, x1 - w * 1.4, y1 - w * 1.4),
                 max(0.5, rad - w), outline=rgba(HULL, 160), width=max(0.7, w * 0.55))


def bolts(cv, cx, cy, r, count, br=1.5, angle0=0.0, col=HULL_L, hole=DARK):
    for i in range(count):
        x, y = polar(cx, cy, r, angle0 + i * 360.0 / count)
        cv.circle(x, y, br, hole)
        cv.circle(x, y, br * 0.55, col)


def vents(cv, x, y, w, h, n, vertical=True, col=DARK, hi=HULL_L):
    if vertical:
        step = w / n
        for i in range(n):
            x0 = x + step * i + step * 0.22
            cv.rect((x0, y, x0 + step * 0.56, y + h), fill=col)
            cv.rect((x0 + step * 0.56, y, x0 + step * 0.56 + 0.7, y + h), fill=rgba(hi, 170))
    else:
        step = h / n
        for i in range(n):
            y0 = y + step * i + step * 0.22
            cv.rect((x, y0, x + w, y0 + step * 0.56), fill=col)
            cv.rect((x, y0 + step * 0.56, x + w, y0 + step * 0.56 + 0.7), fill=rgba(hi, 170))


# ===================================================================== core (6x6)

def make_core():
    S = 192
    cx = cy = S / 2
    c = Cv(S)
    plate(c, S, inset=5, rad=26, face=HULL_M, edge=OUTLINE, edge_w=3.2, screws=False)
    # outer armor band
    c.rrect((14, 14, S - 14, S - 14), 20, fill=HULL, outline=rgba(OUTLINE, 220), width=2.2)
    c.rrect((18, 18, S - 18, S - 18), 17, outline=rgba(HULL_HI, 120), width=1.2)
    # outer armor segments on the four sides
    for (x0, y0, x1, y1) in ((30, 20, S - 30, 38), (30, S - 38, S - 30, S - 20),
                             (20, 30, 38, S - 30), (S - 38, 30, S - 20, S - 30)):
        c.rrect((x0, y0, x1, y1), 5, fill=HULL_L, outline=rgba(OUTLINE, 210), width=1.5)
        c.line([(x0 + 6, y0 + 5), (x1 - 6, y0 + 5)], fill=rgba(HULL_HI, 180), width=1.2)
    # corner blocks with big bolts
    for (sx, sy) in ((1, 1), (-1, 1), (1, -1), (-1, -1)):
        bx = cx + sx * 68
        by = cy + sy * 68
        c.rrect((bx - 17, by - 17, bx + 17, by + 17), 8, fill=HULL_D, outline=OUTLINE, width=2.0)
        c.circle(bx, by, 8.5, fill=HULL, outline=rgba(OUTLINE, 230), width=1.6)
        c.circle(bx, by, 4.0, fill=HULL_HI)
        c.line([(bx - 4.5, by - 4.5), (bx + 4.5, by + 4.5)], fill=rgba(OUTLINE, 190), width=1.6)
        # conduit to the center ring
        ang = math.degrees(math.atan2(sy, sx))
        p1 = polar(cx, cy, 48, ang)
        p2 = polar(cx, cy, 78, ang)
        c.line([p1, p2], fill=HULL_D, width=8.0)
        c.line([p1, p2], fill=rgba(CYAN_D, 220), width=2.2)
        c.line([p1, p2], fill=rgba(CYAN_L, 150), width=0.9)
    # top and bottom status vents
    vents(c, cx - 26, 24, 52, 9, 7, True, col=DARK, hi=HULL_HI)
    vents(c, cx - 26, S - 33, 52, 9, 7, True, col=DARK, hi=HULL_HI)
    # inner deck
    recess(c, (36, 36, S - 36, S - 36), 15, fill=(50, 58, 68, 255), outline=OUTLINE, width=2.4)
    c.rrect((40, 40, S - 40, S - 40), 12, fill=(38, 45, 54, 255))
    # reactor well
    c.circle(cx, cy, 48, fill=SHADOW)
    c.circle(cx, cy, 46, fill=(27, 36, 46, 255), outline=OUTLINE, width=2.6)
    c.circle(cx, cy, 42.5, fill=(22, 34, 46, 255))
    # rotating-looking segmented ring (static ticks)
    for k in range(12):
        a = k * 30.0 + 15
        p1 = polar(cx, cy, 37.0, a - 7)
        p2 = polar(cx, cy, 37.0, a + 7)
        c.line([p1, p2], fill=HULL_L, width=3.0)
    c.circle(cx, cy, 34.5, outline=rgba(CYAN_D, 210), width=2.2)
    c.circle(cx, cy, 30.0, fill=rgba(CYAN_D, 90), outline=CYAN, width=3.0)
    c.circle(cx, cy, 24.5, fill=rgba(CYAN, 120))
    # central crystal
    c.poly(hexagon(cx, cy, 21.0, 30), fill=CYAN_D, outline=CYAN_L, width=2.0)
    c.poly(hexagon(cx, cy, 15.0, 30), fill=CYAN)
    c.poly(hexagon(cx, cy, 9.0, 30), fill=CYAN_L)
    c.poly(hexagon(cx, cy, 4.2, 30), fill=WHITE)
    # inner struts
    for ang in (0, 90, 180, 270):
        c.line([polar(cx, cy, 46, ang), polar(cx, cy, 41, ang)], fill=HULL_L, width=3.2)
    c.save_rect("shield-core", S, S)

    # team overlay: tinted in code with team.color (drawn at 0.85 alpha)
    t = Cv(S)
    t.circle(cx, cy, 41.0, outline=(255, 255, 255, 225), width=4.2)
    t.circle(cx, cy, 46.0, outline=(255, 255, 255, 120), width=2.0)
    for ang in (0, 90, 180, 270):
        t.line([polar(cx, cy, 48, ang), polar(cx, cy, 64, ang)], fill=(255, 255, 255, 230), width=6.0)
        x, y = polar(cx, cy, 68, ang)
        t.circle(x, y, 3.2, fill=(255, 255, 255, 240))
    for ang in (45, 135, 225, 315):
        x0, y0 = polar(cx, cy, 56, ang - 10)
        x1, y1 = polar(cx, cy, 56, ang)
        x2, y2 = polar(cx, cy, 56, ang + 10)
        t.line([(x0, y0), (x1, y1), (x2, y2)], fill=(255, 255, 255, 210), width=4.2)
    t.save_rect("shield-core-team", S, S)

    # glow overlay (white; tinted with team color in code)
    g = Cv(S)
    steps = 34
    for i in range(steps, 0, -1):
        tt = i / steps
        rr = 92 * tt
        a = int(135 * (1 - tt) ** 2.3)
        g.circle(cx, cy, rr, (255, 255, 255, a))
    g.circle(cx, cy, 41, outline=(255, 255, 255, 205), width=4.0)
    g.circle(cx, cy, 28, outline=(255, 255, 255, 150), width=2.4)
    for ang in range(0, 360, 45):
        g.line([polar(cx, cy, 44, ang), polar(cx, cy, 86, ang)], fill=(255, 255, 255, 130), width=3.2)
    g.save_rect("shield-core-glow", S, S, blur=1.3)


# ===================================================================== core extension (2x2)

def make_extension():
    S = 64
    cx = cy = S / 2
    c = Cv(S)
    plate(c, S, inset=3, rad=10, face=HULL, edge=OUTLINE, edge_w=2.0, screws=False)
    c.rrect((8.5, 8.5, S - 8.5, S - 8.5), 7, fill=HULL_D, outline=OUTLINE, width=1.6)
    c.rrect((10.5, 10.5, S - 10.5, S - 10.5), 5.5, outline=rgba(HULL_L, 150), width=1.0)
    # four connector pads (can link to core/extension on any side)
    for ang in (0, 90, 180, 270):
        p0 = polar(cx, cy, 22.5, ang)
        p1 = polar(cx, cy, 29.0, ang)
        c.line([p0, p1], fill=OUTLINE, width=6.4)
        c.line([p0, p1], fill=HULL_L, width=4.2)
        c.line([p0, p1], fill=rgba(CYAN, 180), width=1.4)
    # central reactor
    c.circle(cx, cy, 17.5, fill=SHADOW)
    c.circle(cx, cy, 16.5, fill=(26, 35, 45, 255), outline=OUTLINE, width=1.8)
    c.circle(cx, cy, 13.2, outline=rgba(CYAN, 225), width=2.4)
    c.circle(cx, cy, 10.4, fill=rgba(CYAN_D, 95), outline=rgba(CYAN_L, 180), width=1.1)
    c.poly(hexagon(cx, cy, 8.0, 30), fill=CYAN_D, outline=CYAN_L, width=1.3)
    c.poly(hexagon(cx, cy, 5.4, 30), fill=CYAN)
    c.poly(hexagon(cx, cy, 2.4, 30), fill=WHITE)
    # corner screws
    for (sx, sy) in ((1, 1), (-1, 1), (1, -1), (-1, -1)):
        bx = cx + sx * 20.5
        by = cy + sy * 20.5
        c.circle(bx, by, 2.2, fill=DARK)
        c.circle(bx, by, 1.1, fill=HULL_L)
    c.save("shield-core-extension")

    t = Cv(S)
    t.circle(cx, cy, 14.2, outline=(255, 255, 255, 230), width=2.6)
    for ang in (0, 90, 180, 270):
        t.line([polar(cx, cy, 18.6, ang), polar(cx, cy, 23.0, ang)], fill=(255, 255, 255, 225), width=3.2)
    for ang in (45, 135, 225, 315):
        x, y = polar(cx, cy, 21.5, ang)
        t.circle(x, y, 1.7, fill=(255, 255, 255, 235))
    t.save("shield-core-extension-team")


# ===================================================================== cooler (2x2)

def make_cooler():
    S = 64
    cx = cy = S / 2
    c = Cv(S)
    plate(c, S, inset=3, rad=10, face=HULL, edge=OUTLINE, edge_w=2.0, screws=False)
    # corner frost intake grilles
    for (x, y) in ((8.5, 8.5), (S - 20.5, 8.5), (8.5, S - 20.5), (S - 20.5, S - 20.5)):
        c.rrect((x, y, x + 12, y + 12), 3.0, fill=(42, 56, 68, 255), outline=OUTLINE, width=1.4)
        for k in range(3):
            yy = y + 3.0 + k * 3.0
            c.line([(x + 2.2, yy), (x + 9.8, yy)], fill=rgba(ICE, 210), width=1.2)
    # fan housing
    c.circle(cx, cy, 25.0, fill=SHADOW)
    c.circle(cx, cy, 24.0, fill=HULL_D, outline=OUTLINE, width=2.0)
    c.circle(cx, cy, 21.8, fill=(28, 36, 45, 255), outline=rgba(HULL_L, 190), width=1.3)
    # fan blades (8)
    n = 8
    for i in range(n):
        a = i * 360.0 / n
        pts = [polar(cx, cy, 4.6, a + 2), polar(cx, cy, 16.0, a + 6), polar(cx, cy, 19.2, a + 24),
               polar(cx, cy, 13.0, a + 33), polar(cx, cy, 4.6, a + 22)]
        c.poly(pts, fill=HULL_M, outline=rgba(OUTLINE, 230), width=1.0)
        c.line([polar(cx, cy, 7.0, a + 6), polar(cx, cy, 16.8, a + 20)], fill=rgba(HULL_HI, 170), width=1.1)
        c.line([polar(cx, cy, 5.6, a + 24), polar(cx, cy, 15.0, a + 31)], fill=rgba(ICE, 140), width=1.1)
    # hub
    c.circle(cx, cy, 7.4, fill=HULL_L, outline=OUTLINE, width=1.6)
    c.circle(cx, cy, 5.2, fill=(34, 48, 62, 255), outline=rgba(ICE, 200), width=1.2)
    c.circle(cx, cy, 2.6, fill=CYAN_L)
    c.circle(cx, cy, 1.1, fill=WHITE)
    # coolant droplets on the rim
    for ang in (45, 135, 225, 315):
        x, y = polar(cx, cy, 21.0, ang)
        c.circle(x, y, 1.5, fill=ICE)
    c.save("shield-cooler")


# ===================================================================== relay (1x1)

def make_relay():
    S = 32
    cx = cy = S / 2
    c = Cv(S)
    plate(c, S, inset=2.2, rad=6, face=HULL, edge=OUTLINE, edge_w=1.6, screws=False)
    # contact pins on four sides
    for ang in (0, 90, 180, 270):
        p0 = polar(cx, cy, 9.0, ang)
        p1 = polar(cx, cy, 13.6, ang)
        c.line([p0, p1], fill=OUTLINE, width=4.2)
        c.line([p0, p1], fill=HULL_L, width=2.4)
        c.line([p0, p1], fill=rgba(AMBER, 235), width=1.0)
    # glowing amber node
    c.circle(cx, cy, 9.8, fill=SHADOW)
    c.circle(cx, cy, 9.0, fill=(34, 40, 46, 255), outline=OUTLINE, width=1.4)
    c.circle(cx, cy, 6.8, outline=rgba(AMBER, 235), width=1.8)
    c.circle(cx, cy, 4.6, fill=rgba(AMBER, 110))
    c.poly(hexagon(cx, cy, 3.9, 30), fill=AMBER)
    c.poly(hexagon(cx, cy, 1.8, 30), fill=GOLD_L)
    c.circle(cx, cy, 0.8, fill=WHITE)
    c.save("shield-energy-relay")


# ===================================================================== projectors (tiers)

def make_projector(tier):
    if tier == 1:
        S = 64
        accent, accent_l, accent_d = CYAN, CYAN_L, CYAN_D
        petals = 4
        rings = 1
    elif tier == 2:
        S = 96
        accent, accent_l, accent_d = BLUE, BLUE_L, (49, 98, 186, 255)
        petals = 6
        rings = 2
    else:
        S = 96
        accent, accent_l, accent_d = GOLD, GOLD_L, (186, 124, 44, 255)
        petals = 8
        rings = 3

    cx = cy = S / 2
    k = S / 64.0
    c = Cv(S)
    plate(c, S, inset=3.0 * k, rad=10 * k, face=HULL, edge=OUTLINE, edge_w=2.0 * k, screws=False)

    # corner armor pads with screws
    pad = 13.0 * k
    for (px, py) in ((6.2 * k, 6.2 * k), (S - 6.2 * k - pad, 6.2 * k),
                     (6.2 * k, S - 6.2 * k - pad), (S - 6.2 * k - pad, S - 6.2 * k - pad)):
        c.rrect((px, py, px + pad, py + pad), 3.4 * k, fill=HULL_L, outline=OUTLINE, width=1.4 * k)
        c.line([(px + 2.6 * k, py + 2.2 * k), (px + pad - 2.6 * k, py + 2.2 * k)],
               fill=rgba(HULL_HI, 190), width=1.2 * k)
        c.circle(px + pad / 2, py + pad / 2, 2.0 * k, fill=DARK)
        c.circle(px + pad / 2 - 0.35 * k, py + pad / 2 - 0.35 * k, 0.95 * k, fill=HULL_L)

    # side heatsink slats
    for side in (0, 1):
        for i in range(4):
            if side == 0:
                x0, y0 = 8.0 * k, 24.5 * k + i * 3.5 * k
            else:
                x0, y0 = S - 13.0 * k, 24.5 * k + i * 3.5 * k
            c.rrect((x0, y0, x0 + 5.0 * k, y0 + 1.9 * k), 0.8 * k, fill=DARK)
            c.line([(x0 + 0.6 * k, y0 + 0.55 * k), (x0 + 4.4 * k, y0 + 0.55 * k)],
                   fill=rgba(HULL_HI, 170), width=0.8 * k)

    # base well
    well = 23.0 * k if tier == 1 else 27.0 * k
    c.circle(cx, cy, well + 2.4 * k, fill=SHADOW)
    c.circle(cx, cy, well + 1.4 * k, fill=HULL_D, outline=OUTLINE, width=2.0 * k)
    c.circle(cx, cy, well + 0.2 * k, fill=(27, 35, 44, 255), outline=rgba(HULL_L, 180), width=1.2 * k)

    # emitter petals around the lens
    fin_out = well - 0.8 * k
    fin_in = well * 0.60
    for i in range(petals):
        a = i * 360.0 / petals
        half = 360.0 / petals * 0.30
        pts = [polar(cx, cy, fin_in, a - half * 0.55), polar(cx, cy, fin_out, a - half),
               polar(cx, cy, fin_out + 1.6 * k, a), polar(cx, cy, fin_out, a + half),
               polar(cx, cy, fin_in, a + half * 0.55)]
        c.poly(pts, fill=HULL_L, outline=OUTLINE, width=1.2 * k)
        c.line([polar(cx, cy, fin_in + 1.5 * k, a), polar(cx, cy, fin_out - 0.5 * k, a)],
               fill=rgba(HULL_HI, 200), width=1.1 * k)

    # lens rings
    lens = well * 0.64
    c.circle(cx, cy, lens + 1.3 * k, fill=SHADOW)
    c.circle(cx, cy, lens, fill=(20, 30, 40, 255), outline=rgba(HULL_HI, 230), width=1.8 * k)
    # glowing lens surface
    c.gradient_circle(cx, cy, lens * 0.86, lerp_col(accent_l, accent, 0.35), accent_d)
    for j in range(rings):
        rr = lens * (0.86 - j * 0.22)
        c.circle(cx, cy, rr, outline=rgba(accent_l if j == 0 else accent, 235), width=(2.4 - j * 0.35) * k)
    c.circle(cx, cy, lens * 0.30, fill=rgba(accent_l, 235))
    c.circle(cx, cy, lens * 0.16, fill=WHITE)
    # diagonal glint
    c.line([polar(cx, cy, lens * 0.42, 215), polar(cx, cy, lens * 0.62, 215)],
           fill=rgba(WHITE, 190), width=1.5 * k)

    # tier pips along the bottom edge
    pips = tier + 2
    for i in range(pips):
        px = cx - (pips - 1) * 2.3 * k + i * 4.6 * k
        py = S - 6.8 * k
        c.circle(px, py, 1.35 * k, fill=rgba(accent_d, 240))
        c.circle(px, py, 0.95 * k, fill=accent_l)
    c.save("shield-projector-t%d" % tier)

    # team overlay
    t = Cv(S)
    t.circle(cx, cy, lens + 2.6 * k, outline=(255, 255, 255, 230), width=2.8 * k)
    for i in range(4):
        a = 45 + i * 90
        p1 = polar(cx, cy, lens + 5.2 * k, a)
        p2 = polar(cx, cy, lens + 8.4 * k, a)
        t.line([p1, p2], fill=(255, 255, 255, 215), width=3.0 * k)
    t.save("shield-projector-t%d-team" % tier)

    # glow (white, tinted by team color in code)
    g = Cv(S)
    halo_r = S * 0.48
    steps = 34
    for i in range(steps, 0, -1):
        tt = i / steps
        g.circle(cx, cy, halo_r * tt, (255, 255, 255, int(125 * (1 - tt) ** 2.2)))
    g.circle(cx, cy, lens + 2.4 * k, outline=(255, 255, 255, 215), width=2.6 * k)
    g.circle(cx, cy, lens * 0.55, fill=(255, 255, 255, 110))
    rays = petals
    for i in range(rays):
        a = i * 360.0 / rays + 180.0 / rays
        p1 = polar(cx, cy, lens + 5.0 * k, a)
        p2 = polar(cx, cy, halo_r * 0.94, a)
        g.line([p1, p2], fill=(255, 255, 255, 140), width=2.4 * k)
    g.save("shield-projector-glow-%d" % tier, blur=0.9 * k)


# ===================================================================== liquid icon: supercooled-cryogen

def make_supercooled_cryogen_icon():
    """Generate the transparent DROPLET liquid icon for supercooled-cryogen.

    A glossy icy-blue teardrop (pointed tip at the top, round bulb at the
    bottom) with a deep saturated rim, bright upper-left specular highlight,
    cyan bounce light on the lower-right and a delicate frost snowflake inside.
    Transparent background — no plate, no circle/orb silhouette.
    """
    S = 64
    Q = 8                      # 8x supersampling for clean anti-aliasing
    big = S * Q
    img = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    px = img.load()

    cx = 32.0
    apex_y = 6.5               # pointed top of the drop
    bot_y = 58.5               # bottom of the round bulb
    bulb_cy = 38.0             # centre of the round lower bulb
    R = 20.0                   # bulb radius
    # Tangent points from the apex to the bulb circle (smooth teardrop profile).
    tan_y = bulb_cy - (R * R) / (bulb_cy - apex_y)          # 25.10
    tan_w = R * math.sqrt(1.0 - ((bulb_cy - tan_y) / R) ** 2)  # 15.27

    c_top = (22, 118, 208)
    c_mid = (42, 164, 236)
    c_deep = (10, 58, 134)
    c_ice = (132, 226, 255)
    c_hot = (235, 252, 255)

    def mix3(a, b, t):
        return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)

    def smoothstep(e0, e1, x):
        t = max(0.0, min(1.0, (x - e0) / (e1 - e0)))
        return t * t * (3.0 - 2.0 * t)

    def half_width(y):
        if y < apex_y or y > bot_y:
            return 0.0
        if y < tan_y:
            return tan_w * (y - apex_y) / (tan_y - apex_y)
        dy = y - bulb_cy
        v = R * R - dy * dy
        return math.sqrt(v) if v > 0.0 else 0.0

    y0 = max(0, int((apex_y - 1.0) * Q))
    y1 = min(big, int((bot_y + 1.5) * Q))
    for iy in range(y0, y1):
        y = (iy + 0.5) / Q
        w = half_width(y)
        if w <= 0.0:
            continue
        x0 = max(0, int((cx - w - 1.0) * Q))
        x1 = min(big, int((cx + w + 1.0) * Q))
        for ix in range(x0, x1):
            x = (ix + 0.5) / Q
            dx = x - cx
            adx = abs(dx)
            cov = max(0.0, min(1.0, (w - adx) * Q * 0.9 + 0.5))
            if cov <= 0.0:
                continue

            t = (y - apex_y) / (bot_y - apex_y)
            # Vertical icy gradient: clear blue tip -> bright cyan middle -> deep blue base.
            if t < 0.55:
                col = mix3(c_top, c_mid, t / 0.55)
            else:
                col = mix3(c_mid, c_deep, (t - 0.55) / 0.45)

            # Light from the upper-left: bright icy core inside the drop.
            gx = (x - (cx - 8.2)) / 24.0
            gy = (y - 29.0) / 31.0
            g = max(0.0, 1.0 - math.sqrt(gx * gx + gy * gy))
            col = mix3(col, c_ice, smoothstep(0.22, 0.95, g) * 0.85)
            col = mix3(col, c_hot, smoothstep(0.72, 1.0, g) * 0.50)

            nx = dx / max(w, 0.001)
            # Deep saturated side rim for contrast on both light and dark terrain.
            edge = smoothstep(0.76, 1.0, abs(nx))
            col = mix3(col, c_deep, 0.44 * edge)
            # Soft cyan bounce light on the lower-right inner side.
            bounce = smoothstep(0.60, 1.0, t) * smoothstep(0.10, 0.95, nx) * (1.0 - edge * 0.55)
            col = mix3(col, (172, 240, 255), 0.34 * bounce)
            # Slight bottom darkening so the bulb reads volumetric.
            col = mix3(col, c_deep, 0.22 * smoothstep(0.88, 1.0, t))

            px[ix, iy] = (int(col[0] + 0.5), int(col[1] + 0.5), int(col[2] + 0.5), int(cov * 255.0 + 0.5))

    # --- overlay: frost snowflake, glossy highlights, glints -----------------
    ov = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    od = ImageDraw.Draw(ov, "RGBA")
    sc = lambda v: v * Q

    # delicate six-arm frost crystal inside the drop (soft, not noisy)
    fx, fy, fr = 32.6, 40.2, 8.4

    def flake(draw, ox, oy, fill, w_main, w_branch):
        for k in range(6):
            a = 90.0 + k * 60.0
            p0 = (sc(fx + ox), sc(fy + oy))
            p1 = (sc(fx + ox + math.cos(math.radians(a)) * fr),
                  sc(fy + oy + math.sin(math.radians(a)) * fr))
            draw.line([p0, p1], fill=fill, width=int(round(w_main)))
            for frac, blen in ((0.56, 2.9), (0.80, 1.9)):
                bx = fx + ox + math.cos(math.radians(a)) * fr * frac
                by = fy + oy + math.sin(math.radians(a)) * fr * frac
                for side in (-1, 1):
                    ba = a + side * 60.0
                    b2 = (sc(bx + math.cos(math.radians(ba)) * blen),
                          sc(by + math.sin(math.radians(ba)) * blen))
                    draw.line([(sc(bx), sc(by)), b2], fill=fill, width=int(round(w_branch)))

    flake(od, 0.55, 0.75, (12, 64, 138, 105), sc(1.9), sc(1.5))
    flake(od, 0.0, 0.0, (226, 250, 255, 185), sc(1.55), sc(1.25))
    flake(od, 0.0, 0.0, (255, 255, 255, 150), sc(0.62), sc(0.5))
    od.ellipse([sc(fx - 1.35), sc(fy - 1.35), sc(fx + 1.35), sc(fy + 1.35)], fill=(240, 253, 255, 205))

    # big glossy specular highlight following the upper-left flank (two ovals)
    od.ellipse([sc(21.3), sc(24.6), sc(28.3), sc(36.8)], fill=(255, 255, 255, 92))
    od.ellipse([sc(21.6), sc(35.2), sc(27.4), sc(44.0)], fill=(255, 255, 255, 86))
    od.ellipse([sc(22.7), sc(26.2), sc(26.7), sc(35.2)], fill=(255, 255, 255, 165))
    od.ellipse([sc(23.1), sc(36.2), sc(26.2), sc(42.2)], fill=(255, 255, 255, 150))
    od.ellipse([sc(23.6), sc(27.6), sc(25.4), sc(31.6)], fill=(255, 255, 255, 240))

    # tiny bright sparkle near the tip-left and a soft glint on the lower-right
    sx, sy = 22.6, 19.6
    od.polygon([(sc(sx), sc(sy - 3.2)), (sc(sx + 0.85), sc(sy - 0.85)), (sc(sx + 3.2), sc(sy)),
                (sc(sx + 0.85), sc(sy + 0.85)), (sc(sx), sc(sy + 3.2)), (sc(sx - 0.85), sc(sy + 0.85)),
                (sc(sx - 3.2), sc(sy)), (sc(sx - 0.85), sc(sy - 0.85))], fill=(255, 255, 255, 235))
    od.ellipse([sc(41.3), sc(47.2), sc(44.5), sc(50.4)], fill=(210, 247, 255, 150))
    for (qx_, qy_, qr_, qa_) in ((44.6, 21.5, 0.85, 150), (39.8, 52.0, 0.65, 120)):
        od.ellipse([sc(qx_ - qr_), sc(qy_ - qr_), sc(qx_ + qr_), sc(qy_ + qr_)], fill=(255, 255, 255, qa_))

    img = Image.alpha_composite(img, ov)
    out = img.resize((S, S), Image.LANCZOS)
    out.save(os.path.join(ITEMS, "supercooled-cryogen.png"))


# ===================================================================== template projector (4x4)

def make_template_projector():
    S = 128
    cx = cy = S / 2
    c = Cv(S)
    # 4x4-tile heavy hull plate.
    plate(c, S, inset=5, rad=18, face=HULL, edge=OUTLINE, edge_w=3.0, screws=False)
    c.rrect((11, 11, S - 11, S - 11), 14, fill=HULL_D, outline=OUTLINE, width=2.4)
    c.rrect((14.5, 14.5, S - 14.5, S - 14.5), 11, outline=rgba(HULL_L, 150), width=1.4)
    # Corner anchor bolts and armor notches.
    for (sx, sy) in ((1, 1), (-1, 1), (1, -1), (-1, -1)):
        bx = cx + sx * 53.5
        by = cy + sy * 53.5
        c.circle(bx, by, 3.6, fill=DARK)
        c.circle(bx, by, 1.9, fill=HULL_L)
        c.line([(cx + sx * 42.0, cy + sy * 58.5), (cx + sx * 49.0, cy + sy * 58.5)],
               fill=rgba(HULL_HI, 150), width=1.2)
    # Four holographic emitter pads in the corners (2x2 layout on a 4x4 hull).
    for (sx, sy) in ((1, 1), (-1, 1), (1, -1), (-1, -1)):
        px = cx + sx * 43.0 - 11.0
        py = cy + sy * 43.0 - 11.0
        c.rrect((px, py, px + 22.0, py + 22.0), 5.0, fill=DARK, outline=OUTLINE, width=2.0)
        c.rrect((px + 2.5, py + 2.5, px + 19.5, py + 19.5), 3.6, outline=rgba(HULL_L, 140), width=1.0)
        c.circle(px + 11.0, py + 11.0, 5.6, outline=rgba(CYAN_D, 200), width=1.6)
        c.circle(px + 11.0, py + 11.0, 3.7, fill=CYAN_D)
        c.circle(px + 11.0, py + 11.0, 2.5, fill=CYAN)
        c.circle(px + 10.2, py + 10.2, 1.2, fill=WHITE)
    # Central projector dish (scaled for 4 tiles).
    c.circle(cx, cy, 45.0, fill=SHADOW)
    c.circle(cx, cy, 43.0, fill=HULL_D, outline=OUTLINE, width=3.0)
    c.circle(cx, cy, 39.4, fill=(27, 38, 49, 255), outline=rgba(HULL_L, 190), width=2.0)
    c.circle(cx, cy, 35.4, outline=rgba(CYAN, 205), width=2.2)
    c.circle(cx, cy, 31.0, outline=rgba(CYAN_D, 170), width=1.2)
    # Blueprint grid inside the dish.
    for g in (-19.0, -9.5, 0.0, 9.5, 19.0):
        half = math.sqrt(max(0.0, 30.0 * 30.0 - g * g))
        c.line([(cx + g, cy - half), (cx + g, cy + half)], fill=rgba(CYAN, 85), width=1.0)
        c.line([(cx - half, cy + g), (cx + half, cy + g)], fill=rgba(CYAN, 85), width=1.0)
    # Large and small holographic hexagon overlays (matches shield cell theme).
    c.poly(hexagon(cx, cy, 26.0, 30), fill=rgba(CYAN_D, 80), outline=CYAN_L, width=2.0)
    c.poly(hexagon(cx, cy, 19.5, 30), outline=rgba(CYAN, 180), width=1.3)
    c.poly(hexagon(cx, cy, 12.5, 30), fill=CYAN, outline=CYAN_L, width=1.5)
    # Lens core.
    c.circle(cx, cy, 8.0, fill=(24, 48, 64, 255), outline=WHITE, width=2.0)
    c.circle(cx, cy, 4.6, fill=CYAN_L)
    c.circle(cx, cy, 2.4, fill=WHITE)
    # Four cardinal projector nozzles.
    for ang in (0, 90, 180, 270):
        x0, y0 = polar(cx, cy, 43.5, ang)
        x1, y1 = polar(cx, cy, 50.5, ang)
        c.line([(x0, y0), (x1, y1)], fill=OUTLINE, width=8.0)
        c.line([(x0, y0), (x1, y1)], fill=HULL_L, width=5.0)
        c.line([(x0, y0), (x1, y1)], fill=rgba(CYAN, 225), width=1.8)
        nx, ny = polar(cx, cy, 52.0, ang)
        c.circle(nx, ny, 2.0, fill=CYAN_L)
    # Top status strip and bottom vent grille.
    c.rrect((cx - 20.0, 14.0, cx + 20.0, 20.0), 2.5, fill=DARK, outline=OUTLINE, width=1.3)
    for k in range(4):
        c.circle(cx - 13.5 + k * 9.0, 17.0, 1.8, fill=CYAN if k < 3 else CYAN_D)
    vents(c, cx - 22.0, S - 21.5, 44.0, 8.0, 7, False, col=DARK, hi=HULL_HI)
    # Subtle team-neutral cyan rim glow dot accents.
    for ang in (45, 135, 225, 315):
        x, y = polar(cx, cy, 48.0, ang)
        c.circle(x, y, 1.5, fill=rgba(CYAN_L, 200))
    c.save("shield-template-projector")


# ===================================================================== main

def main():
    # Remove sprites of removed content (delta shield-energy generator/battery).
    for stale in ("shield-energy-generator.png", "shield-energy-battery.png", "shield-part-storage.png", "supercooled-cryogen.png"):
        p = os.path.join(BLOCKS, stale)
        if os.path.exists(p):
            os.remove(p)
    p = os.path.join(ITEMS, "shield-part.png")
    if os.path.exists(p):
        os.remove(p)

    make_core()
    make_extension()
    make_cooler()
    make_relay()
    for t in (1, 2, 3):
        make_projector(t)
    make_template_projector()
    make_supercooled_cryogen_icon()
    print("Sprites generated in", BLOCKS)


if __name__ == "__main__":
    main()
