#!/usr/bin/env python3
"""Builds every graphic of the app from one drawing: art/cloudless-ride.svg.

    python3 tools/make_graphics.py                  # writes the files below
    python3 tools/make_graphics.py --preview a.gif  # also a GIF of the splash, as the app plays it

Writes:
    app/src/main/res/drawable/ic_launcher_foreground.xml   launcher icon (colour)
    app/src/main/res/drawable/ic_launcher_monochrome.xml   launcher icon (one colour, for themed icons)
    app/src/main/res/drawable/splash_icon.xml              splash screen animation
    app/src/main/res/drawable/about_anim.xml               About screen animation (plays once)
    app/src/main/res/drawable/about_icon.xml               About screen picture after it
    docs/icon.png                                          README picture (needs rsvg-convert)

Needs Python 3 only; the PNG and the preview need rsvg-convert (librsvg), the preview also Pillow.

The drawing's element ids matter: road, rear-wheel, front-wheel, seatstay, main-frame, top-tube,
front-fork, head, torso, arm, leg. Change the shapes freely; keep the ids and the point counts
(arm and leg: shoulder/hip, elbow/knee, hand/foot).

The splash animation (0.6 s, then pedalling on the flat until the app is ready):
the rider pedals, the body dips twice per crank turn, the hands stay on the bar, speed lines slide
back, the climb levels out, and a small cloud behind the rider drifts off and fades: the ride ends cloudless. Android plays it on its render thread, which animates numbers
(rotations, positions, opacity) frame by frame but morphs shapes only from start to end. So the
legs and arms are jointed: thigh and shin (upper arm and forearm) are lines in nested groups that
rotate at the hip and knee (shoulder and elbow).
"""
import math, os, re, shutil, subprocess, sys, tempfile
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SVG = os.path.join(ROOT, "art", "cloudless-ride.svg")
RES = os.path.join(ROOT, "app", "src", "main", "res", "drawable")
NS = {"s": "http://www.w3.org/2000/svg"}

# ---- read the drawing ----------------------------------------------------------------------
ET.register_namespace("", NS["s"])
tree = ET.parse(SVG)
EL = {e.get("id"): e for e in tree.iter() if e.get("id")}

def nums(s): return [float(v) for v in re.findall(r"-?\d+(?:\.\d+)?", s)]
def pts(e): v = nums(e.get("points")); return [(v[i], v[i + 1]) for i in range(0, len(v), 2)]

def style(e):
    """Stroke and fill for an element, inherited from its groups like SVG does."""
    chain, node = [], e
    parents = {c: p for p in tree.iter() for c in p}
    while node is not None:
        chain.append(node); node = parents.get(node)
    st = {}
    for n in reversed(chain):
        for k in ("fill", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin"):
            if n.get(k) is not None: st[k] = n.get(k)
    return st

def path_of(e):
    tag = e.tag.split("}")[-1]
    if tag == "circle":
        cx, cy, r = (float(e.get(k)) for k in ("cx", "cy", "r"))
        return f"M{cx - r:g},{cy:g} a{r:g},{r:g} 0 1,0 {2 * r:g},0 a{r:g},{r:g} 0 1,0 {-2 * r:g},0 Z"
    if tag == "line":
        return "M{:g},{:g} L{:g},{:g}".format(*(float(e.get(k)) for k in ("x1", "y1", "x2", "y2")))
    if tag in ("polyline", "polygon"):
        p = pts(e)
        return "M" + " L".join(f"{x:g},{y:g}" for x, y in p) + (" Z" if tag == "polygon" else "")
    if tag == "path":
        return " ".join(e.get("d").split())
    raise ValueError(tag)

def vd_path(e, d=None, name=None, mono=False, alpha=None, indent="    "):
    """One VectorDrawable <path> for an SVG element (or for path data d with the element's style)."""
    st = style(e)
    a = [f'android:pathData="{d or path_of(e)}"']
    if name: a.insert(0, f'android:name="{name}"')
    col = lambda c: "#FFFFFF" if mono else c.upper()
    fill, stroke = st.get("fill", "#000000"), st.get("stroke", "none")
    if fill != "none": a.append(f'android:fillColor="{col(fill)}"')
    if stroke != "none":
        a += [f'android:strokeColor="{col(stroke)}"', f'android:strokeWidth="{st.get("stroke-width", "1")}"',
              f'android:strokeLineCap="{st.get("stroke-linecap", "butt")}"',
              f'android:strokeLineJoin="{st.get("stroke-linejoin", "miter")}"']
    if alpha is not None: a.append(f'android:strokeAlpha="{alpha}"')
    return indent + "<path\n" + "".join(f"{indent}    {x}\n" for x in a[:-1]) + f"{indent}    {a[-1]} />\n"

ORDER = ["road", "rear-wheel", "front-wheel", "seatstay", "main-frame", "top-tube", "front-fork",
         "head", "torso", "arm", "leg"]
BLUE = style(EL["road"])["stroke"].upper()
FAR = "#4A6491"   # the far leg, behind the bike: the blue at about half brightness

# ---- shared geometry -------------------------------------------------------------------------
def rot(p, c, deg):
    r = math.radians(deg); x, y = p[0] - c[0], p[1] - c[1]
    return (c[0] + x * math.cos(r) - y * math.sin(r), c[1] + x * math.sin(r) + y * math.cos(r))

def bounds_radius(cx, cy, shapes):
    """Furthest reach from (cx, cy) of circles/segments given as (points, half_width)."""
    far = 0
    for ps, hw in shapes:
        for p in ps: far = max(far, math.hypot(p[0] - cx, p[1] - cy) + hw)
    return far

def outline(ids, extra=()):
    """Points with half widths for the named elements (enough to find what encloses them)."""
    out = []
    for i in ids:
        e = EL[i]; tag = e.tag.split("}")[-1]; st = style(e)
        hw = float(st.get("stroke-width", 0)) / 2 if st.get("stroke", "none") != "none" else 0
        if tag == "circle":
            cx, cy, r = (float(e.get(k)) for k in ("cx", "cy", "r"))
            out.append(([(cx + r * math.cos(a / 16 * math.pi), cy + r * math.sin(a / 16 * math.pi)) for a in range(32)], hw))
        elif tag == "line":
            out.append(([(float(e.get("x1")), float(e.get("y1"))), (float(e.get("x2")), float(e.get("y2")))], hw))
        elif tag in ("polyline", "polygon"):
            out.append((pts(e), hw))
        else:
            v = nums(e.get("d")); out.append(([(v[i], v[i + 1]) for i in range(0, len(v), 2)], hw))
    return out + list(extra)

def smallest_circle(shapes):
    best = None
    for gx in range(200, 801, 4):
        for gy in range(200, 801, 4):
            r = bounds_radius(gx, gy, shapes)
            if best is None or r < best[2]: best = (gx, gy, r)
    return best

# ---- launcher icon -------------------------------------------------------------------------
def launcher(mono):
    # The rider and bike sit inside a 31 dp radius around the middle of the 108 dp icon (the
    # adaptive icon's safe zone is 33 dp); the road reaches past it, as on the old icon.
    cx, cy, r = smallest_circle(outline(ORDER[1:]))
    s = 31 / r
    tx, ty = 54 - cx * s, 54 - cy * s
    body = "".join(vd_path(EL[i], mono=mono, indent="        ") for i in ORDER)
    note = "One colour: Pixel themed icons tint it." if mono else "Colour."
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Cloudless Ride launcher icon. {note}
     Made by tools/make_graphics.py from art/cloudless-ride.svg: edit the drawing, not this file. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group android:scaleX="{s:.5f}" android:scaleY="{s:.5f}" android:translateX="{tx:.3f}" android:translateY="{ty:.3f}">
{body}    </group>
</vector>
'''

# ---- splash animation ----------------------------------------------------------------------
SPLASH_FILL = 1.0   # 1 = the bike and rider fill the circle Android shows; smaller leaves room for the speed lines
DUR = 0.6          # seconds: the climb levels out over this time, then the app opens
TURN = 0.8         # seconds per crank turn (75 rpm)
LEVEL = 10.0       # degrees the scene turns to level the climb
BOB, LEAN, SITUP = 6.0, 1.0, 1.0   # body dip (units), lean and sitting up (degrees)
CRANK = 34.0       # crank radius
THIGH, SHIN = 125.0, 150.0          # leg lengths in the animation (a little longer than drawn, for the crank)
FPS = 30           # keyframes per second (Android interpolates between them every frame)

HIP, KNEE0, FOOT0 = pts(EL["leg"])
SH0, ELB0, HAND = pts(EL["arm"])
BB = pts(EL["main-frame"])[1]
UPPER_ARM, FOREARM = math.dist(SH0, ELB0), math.dist(ELB0, HAND)
road_v = nums(EL["road"].get("d"))
R0, RC1, RC2, R3 = [(road_v[i], road_v[i + 1]) for i in range(0, 8, 2)]
PIVOT = (500.0, 700.0)   # the scene levels around here (under the bike)
DASHES = [(650, 60, 0.0), (700, 80, 0.33), (745, 50, 0.66)]   # speed lines: y, length, phase (start behind the rear wheel)
SLOPE = (R3[1] - R0[1]) / (R3[0] - R0[0])
DASH_RUN = 90.0        # how far a speed line slides back before it fades out

def ik(p, q, a, b, bend):
    dx, dy = q[0] - p[0], q[1] - p[1]; d = min(math.hypot(dx, dy), a + b - 0.01)
    al = math.acos(max(-1, min(1, (a * a + d * d - b * b) / (2 * a * d))))
    base = math.atan2(dy, dx) + bend * al
    return (p[0] + a * math.cos(base), p[1] + a * math.sin(base))

def ang(p, q): return math.degrees(math.atan2(q[1] - p[1], q[0] - p[0]))
def ease(x): return (math.cos((x + 1) * math.pi) / 2) + 0.5   # Android's accelerate_decelerate

def splash_lv(t):
    """Splash: the climb levels out over DUR."""
    return ease(min(1.0, t / DUR))

ABOUT_FLAT, ABOUT_BACK = 0.5, 0.5   # About: seconds on the flat, then back onto the climb
ABOUT_LEN = DUR + ABOUT_FLAT + ABOUT_BACK   # 1.6 s, two crank turns, so it ends with the feet as they began

def about_lv(t):
    """About: level out as the splash does, ride on the flat, then back onto the climb (the icon)."""
    if t <= DUR: return ease(t / DUR)
    if t <= DUR + ABOUT_FLAT: return 1.0
    return ease(max(0.0, 1 - (t - DUR - ABOUT_FLAT) / ABOUT_BACK))

def state(t, lv_at=splash_lv):
    """Every animated number at time t (seconds)."""
    lv = lv_at(t)
    th = -math.pi / 2 + 2 * math.pi * t / TURN
    bob = BOB * math.sin(2 * th)
    lean = LEAN * math.sin(2 * th + 0.6) - SITUP * lv
    hip = (HIP[0], HIP[1] + bob)
    v = {"level": LEVEL * lv, "bob": bob, "lean": lean}
    # Legs: thigh angle at the hip, shin angle relative to the thigh
    for name, a in (("near", th), ("far", th + math.pi)):
        foot = (BB[0] + CRANK * math.cos(a), BB[1] + CRANK * math.sin(a))
        knee = ik(hip, foot, THIGH, SHIN, -1)
        v[name + "_thigh"] = ang(hip, knee) - ang(HIP, KNEE_A)
        v[name + "_shin"] = (ang(knee, foot) - ang(KNEE_A, FOOT_A)) - v[name + "_thigh"]
    # Arm: the shoulder moves with the body, the hand stays on the bar
    sh = rot((SH0[0], SH0[1] + bob), hip, lean)
    elb = ik(sh, HAND, UPPER_ARM, FOREARM, 1)
    v["upper_arm"] = ang(sh, elb) - ang(SH0, ELB0) - lean
    v["forearm"] = ang(elb, HAND) - ang(ELB0, HAND) - (v["upper_arm"] + lean)
    # Speed lines slide back along the road and fade, two per crank turn
    for i, (_, _, ph) in enumerate(DASHES):
        p = (2 * t / TURN + ph) % 1
        v[f"dash{i}_x"] = -DASH_RUN * p
        v[f"dash{i}_y"] = -DASH_RUN * p * SLOPE
        v[f"dash{i}_a"] = 1 - p
    return v

# The leg's rest pose in the animation (lengths THIGH and SHIN, foot on the crank at t = 0)
FOOT_A = (BB[0] + CRANK * math.cos(-math.pi / 2), BB[1] + CRANK * math.sin(-math.pi / 2))
KNEE_A = ik(HIP, FOOT_A, THIGH, SHIN, -1)

def road_d(lv):
    """The road from the climbing curve (lv 0) to a straight line (lv 1)."""
    def on_line(x): return (x, R0[1] + (x - R0[0]) * SLOPE)
    c1 = (RC1[0], RC1[1] + lv * (on_line(RC1[0])[1] - RC1[1]))
    c2 = (RC2[0], RC2[1] + lv * (on_line(RC2[0])[1] - RC2[1]))
    return f"M{R0[0]:g},{R0[1]:g} C{c1[0]:.1f},{c1[1]:.1f} {c2[0]:.1f},{c2[1]:.1f} {R3[0]:g},{R3[1]:g}"

# The cloud (the name: the ride ends cloudless). It sits up and to the left of the rider's back, clear of it,
# stays a moment, then drifts back and fades out by the time the road is flat. Viewport units (not scaled with
# the bike), kept inside the circle Android shows. Never on the icon itself.
CLOUD_COLOUR = "#E8EEF8"
CLOUD_AT, CLOUD_SCALE = (360.0, 240.0), 0.95
CLOUD_DRIFT = (-150.0, 6.0)      # how far it moves while the road levels
CLOUD_HOLD, CLOUD_ALPHA = 0.2, 0.92

def cloud_d():
    """The cloud as one shape: three puffs on a rounded base, all drawn the same way round so they merge."""
    k, (ox, oy) = CLOUD_SCALE, CLOUD_AT
    P = lambda x, y: f"{ox + x * k:.1f},{oy + y * k:.1f}"
    def circle(cx, cy, r):
        return f"M{P(cx - r, cy)} a{r * k:.1f},{r * k:.1f} 0 1,0 {2 * r * k:.1f},0 a{r * k:.1f},{r * k:.1f} 0 1,0 {-2 * r * k:.1f},0 Z"
    x, y, w, h, r = -60, 2, 122, 30, 15
    rr = f"{r * k:.1f},{r * k:.1f} 0 0,0"
    base = (f"M{P(x + w - r, y)} L{P(x + r, y)} A{rr} {P(x, y + r)} L{P(x, y + h - r)} A{rr} {P(x + r, y + h)} "
            f"L{P(x + w - r, y + h)} A{rr} {P(x + w, y + h - r)} L{P(x + w, y + r)} A{rr} {P(x + w - r, y)} Z")
    return " ".join([circle(-34, 4, 26), circle(2, -14, 34), circle(38, 4, 24), base])

def cloud_state(t):
    e = ease(min(1.0, t / DUR))
    fade = 1 - ease(min(1.0, max(0.0, (t - CLOUD_HOLD) / (DUR - CLOUD_HOLD))))
    return {"cloud_x": CLOUD_DRIFT[0] * e, "cloud_y": CLOUD_DRIFT[1] * e, "cloud_a": CLOUD_ALPHA * fade}

def dash_d(i):
    y, l, _ = DASHES[i]; x = 250
    return f"M{x},{y:.1f} L{x - l},{y - SLOPE * l:.1f}"

def splash_fit():
    """Scale and offset for the splash. Android shows the animation inside a circle (192 dp of the
    288 dp icon, radius 333 here): the bike and rider fill it at every point of the levelling, the
    road ends and the speed lines may run past its edge, as the road does on the launcher icon."""
    body = outline(ORDER[1:])
    cx, cy, _ = smallest_circle(body)
    worst = 0
    for k in range(0, 61):
        a = k / 60 * LEVEL
        c = rot((cx, cy), PIVOT, a)
        for ps, hw in body:
            for p in ps:
                q = rot(p, PIVOT, a)
                worst = max(worst, math.hypot(q[0] - c[0], q[1] - c[1]) + hw)
    worst += 20                             # the legs reach a little past the drawn leg
    # centre the circle around the bike halfway through the levelling
    c = rot((cx, cy), PIVOT, LEVEL / 2)
    s = 322 / worst * SPLASH_FILL
    return s, 500 - c[0] * s, 500 - c[1] * s

def keyframes(prop, samples, vtype="floatType"):
    k = "".join(f'                <keyframe android:fraction="{f:.4f}" android:value="{val:.2f}" />\n' for f, val in samples)
    return (f'            <propertyValuesHolder android:propertyName="{prop}" android:valueType="{vtype}">\n{k}'
            f'            </propertyValuesHolder>\n')

def animation(kind):
    """The splash ("splash": level out, then pedal on the flat until the app is ready) or the
    About screen's ("about": level out, ride on, back onto the climb, once)."""
    s, tx, ty = splash_fit()
    lv_at = splash_lv if kind == "splash" else about_lv

    def series(key, t0, dur):
        """Keyframes (fraction, value) for one number from t0 for dur seconds."""
        n = round(dur * FPS)
        times = [t0 + i / FPS for i in range(n + 1)]
        if key.startswith("dash"):
            # A speed line jumps back to its start: add the moment just before and at the jump
            j, eps = int(key[4]), 0.001
            ph, k = DASHES[j][2], math.floor(2 * t0 / TURN + DASHES[j][2]) + 1
            while (tw := (k - ph) * TURN / 2) < t0 + dur - eps:
                times = [t for t in times if abs(t - tw) > 2 * eps] + [tw - eps, tw]
                k += 1
            times.sort()
        out = []
        for t in times:
            v = cloud_state(t)[key] if key.startswith("cloud") else state(t, lv_at)[key]
            if key.startswith("dash") and abs(((2 * t / TURN + DASHES[int(key[4])][2]) % 1) - 1) < 0.002:
                v = {"x": -DASH_RUN, "y": -DASH_RUN * SLOPE, "a": 0.0}[key[-1]]
            out.append(((t - t0) / dur, v))
        return out

    def anim(target_key, prop):
        first = DUR if kind == "splash" else ABOUT_LEN
        a = (f'        <objectAnimator android:duration="{int(first * 1000)}" android:interpolator="@android:interpolator/linear">\n'
             + keyframes(prop, series(target_key, 0.0, first)) + "        </objectAnimator>\n")
        if kind == "splash":
            a += (f'        <objectAnimator android:startOffset="{int(DUR * 1000)}" android:duration="{int(TURN * 1000)}"'
                  f' android:repeatCount="infinite" android:interpolator="@android:interpolator/linear">\n'
                  + keyframes(prop, series(target_key, DUR, TURN)) + "        </objectAnimator>\n")
        return a

    targets = []
    def target(name, body):
        targets.append(f'''    <target android:name="{name}">
        <aapt:attr name="android:animation">
            <set>
{body}            </set>
        </aapt:attr>
    </target>
''')
    ind = lambda txt, n: "".join(" " * n + l + "\n" for l in txt.splitlines())
    def tilt(prop, a, b, start, dur, vtype=""):
        return (f'<objectAnimator android:propertyName="{prop}"{vtype} android:startOffset="{int(start * 1000)}" '
                f'android:duration="{int(dur * 1000)}" android:valueFrom="{a}" android:valueTo="{b}" '
                f'android:interpolator="@android:interpolator/accelerate_decelerate" />\n')
    path = ' android:valueType="pathType"'
    lvl = tilt("rotation", 0, f"{LEVEL:g}", 0, DUR)
    road = tilt("pathData", road_d(0), road_d(1), 0, DUR, path)
    if kind == "about":   # and back onto the climb
        lvl += tilt("rotation", f"{LEVEL:g}", 0, DUR + ABOUT_FLAT, ABOUT_BACK)
        road += tilt("pathData", road_d(1), road_d(0), DUR + ABOUT_FLAT, ABOUT_BACK, path)
    def once(key, prop):   # the cloud: over the levelling only, then it stays gone
        return (f'        <objectAnimator android:duration="{int(DUR * 1000)}" android:interpolator="@android:interpolator/linear">\n'
                + keyframes(prop, series(key, 0.0, DUR)) + "        </objectAnimator>\n")
    target("cloud", ind(once("cloud_x", "translateX") + once("cloud_y", "translateY"), 8))
    target("cloud_shape", ind(once("cloud_a", "fillAlpha"), 8))
    target("level", ind(lvl, 16))
    target("road", ind(road, 16))
    for name, key, prop in [("upper", "lean", "rotation"), ("upper_move", "bob", "translateY"), ("hips", "bob", "translateY"), ("hips_near", "bob", "translateY"),
                            ("near_thigh", "near_thigh", "rotation"), ("near_shin", "near_shin", "rotation"),
                            ("far_thigh", "far_thigh", "rotation"), ("far_shin", "far_shin", "rotation"),
                            ("upper_arm", "upper_arm", "rotation"), ("forearm", "forearm", "rotation")]:
        target(name, ind(anim(key, prop), 8))
    for i in range(len(DASHES)):
        target(f"dash{i}", ind(anim(f"dash{i}_x", "translateX") + anim(f"dash{i}_y", "translateY"), 8))
        target(f"dash{i}_line", ind(anim(f"dash{i}_a", "strokeAlpha"), 8))

    leg_el, arm_el = EL["leg"], EL["arm"]
    def leg(prefix, colour):
        st = style(leg_el); w = st["stroke-width"]
        line = lambda nm, a, b: (f'<path android:name="{nm}" android:pathData="M{a[0]:.1f},{a[1]:.1f} L{b[0]:.1f},{b[1]:.1f}" '
                                 f'android:strokeColor="{colour}" android:strokeWidth="{w}" android:strokeLineCap="round" />')
        return f'''<group android:name="{prefix}_thigh" android:pivotX="{HIP[0]:g}" android:pivotY="{HIP[1]:g}">
    {line(prefix + "_thigh_line", HIP, KNEE_A)}
    <group android:name="{prefix}_shin" android:pivotX="{KNEE_A[0]:.1f}" android:pivotY="{KNEE_A[1]:.1f}">
        {line(prefix + "_shin_line", KNEE_A, FOOT_A)}
    </group>
</group>'''
    aw = style(arm_el)["stroke-width"]
    arm_line = lambda nm, a, b: (f'<path android:name="{nm}" android:pathData="M{a[0]:.1f},{a[1]:.1f} L{b[0]:.1f},{b[1]:.1f}" '
                                 f'android:strokeColor="{BLUE}" android:strokeWidth="{aw}" android:strokeLineCap="round" />')
    dashes = "".join(f'''        <group android:name="dash{i}">
            <path android:name="dash{i}_line" android:pathData="{dash_d(i)}" android:strokeColor="{BLUE}" android:strokeWidth="16" android:strokeLineCap="round" />
        </group>
''' for i in range(len(DASHES)))
    static = lambda ids: "".join(vd_path(EL[i], indent="            ") for i in ids)
    size = 288 if kind == "splash" else 160
    drawable = f'''<vector
            android:width="{size}dp"
            android:height="{size}dp"
            android:viewportWidth="1000"
            android:viewportHeight="1000">
    <group android:name="cloud">
        <path android:name="cloud_shape" android:pathData="{cloud_d()}" android:fillColor="{CLOUD_COLOUR}" android:fillAlpha="{CLOUD_ALPHA}" />
    </group>
    <group android:scaleX="{s:.5f}" android:scaleY="{s:.5f}" android:translateX="{tx:.2f}" android:translateY="{ty:.2f}">
    <group android:name="level" android:pivotX="{PIVOT[0]:g}" android:pivotY="{PIVOT[1]:g}">
{dashes}        <group android:name="hips">
{ind(leg("far", FAR), 12)}        </group>
{vd_path(EL["road"], name="road", indent="        ")}{static(["rear-wheel", "front-wheel", "seatstay", "main-frame", "top-tube", "front-fork"])}        <group android:name="upper_move">
        <group android:name="upper" android:pivotX="{HIP[0]:g}" android:pivotY="{HIP[1]:g}">
{static(["head", "torso"])}            <group android:name="upper_arm" android:pivotX="{SH0[0]:g}" android:pivotY="{SH0[1]:g}">
                {arm_line("upper_arm_line", SH0, ELB0)}
                <group android:name="forearm" android:pivotX="{ELB0[0]:g}" android:pivotY="{ELB0[1]:g}">
                    {arm_line("forearm_line", ELB0, HAND)}
                </group>
            </group>
        </group>
        </group>
        <group android:name="hips_near">
{ind(leg("near", BLUE), 12)}        </group>
    </group>
    </group>
</vector>'''
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Cloudless Ride {"splash animation: " + format(DUR, "g") + " s, then pedalling on the flat until the app is ready" if kind == "splash" else "About screen animation: " + format(ABOUT_LEN, "g") + " s, once, ending on the climb like the icon (then the screen shows about_icon)"}.
     Made by tools/make_graphics.py from art/cloudless-ride.svg: edit the drawing or the script, not this file. -->
<animated-vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt">
    <aapt:attr name="android:drawable">
        {ind(drawable, 8).strip()}
    </aapt:attr>
{"".join(targets)}</animated-vector>
'''

def about_icon():
    """The drawing as it is, framed like the animations: the About screen shows it when its animation ends."""
    s, tx, ty = splash_fit()
    body = "".join(vd_path(EL[i], indent="        ") for i in ORDER)
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Cloudless Ride on the About screen, after its animation.
     Made by tools/make_graphics.py from art/cloudless-ride.svg: edit the drawing, not this file. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="160dp"
    android:height="160dp"
    android:viewportWidth="1000"
    android:viewportHeight="1000">
    <group android:scaleX="{s:.5f}" android:scaleY="{s:.5f}" android:translateX="{tx:.2f}" android:translateY="{ty:.2f}">
{body}    </group>
</vector>
'''

# ---- preview: the splash drawn from the same numbers, frame by frame ------------------------
def preview(path):
    from PIL import Image
    s, tx, ty = splash_fit()
    frames, tmp = [], tempfile.mkdtemp()
    def leg_svg(v, prefix, colour, hip):
        k = rot(KNEE_A, HIP, v[prefix + "_thigh"]); k = (k[0], k[1] + v["bob"])
        f = rot(rot(FOOT_A, KNEE_A, v[prefix + "_shin"]), HIP, v[prefix + "_thigh"]); f = (f[0], f[1] + v["bob"])
        return (f'<polyline points="{hip[0]},{hip[1]} {k[0]:.1f},{k[1]:.1f} {f[0]:.1f},{f[1]:.1f}" fill="none" stroke="{colour}" '
                f'stroke-width="48" stroke-linecap="round" stroke-linejoin="round"/>')
    total = DUR + 0.6
    for i in range(int(total * 30)):
        t = i / 30; v = state(t); lv = ease(min(1, t / DUR))
        hip = (HIP[0], HIP[1] + v["bob"])
        up = lambda p: rot((p[0], p[1] + v["bob"]), hip, v["lean"])
        sh = up(SH0)
        e = rot(rot(ELB0, SH0, v["upper_arm"]), HIP, v["lean"]); e = (e[0], e[1] + v["bob"])
        hand = rot(rot(rot(HAND, ELB0, v["forearm"]), SH0, v["upper_arm"]), HIP, v["lean"]); hand = (hand[0], hand[1] + v["bob"])
        hd, ta, tb = up((float(EL["head"].get("cx")), float(EL["head"].get("cy")))), up(pts_line(EL["torso"])[0]), up(pts_line(EL["torso"])[1])
        dash = "".join(f'<path d="{dash_d(j)}" transform="translate({v[f"dash{j}_x"]:.1f} {v[f"dash{j}_y"]:.1f})" stroke="{BLUE}" '
                       f'stroke-width="16" stroke-linecap="round" opacity="{v[f"dash{j}_a"]:.2f}"/>' for j in range(len(DASHES)))
        statics = "".join(ET.tostring(EL[x], encoding="unicode") for x in ("wheels", "bike-frame"))
        cs = cloud_state(t)
        svg = f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1000 1000"><rect width="1000" height="1000" fill="#000"/>
<path d="{cloud_d()}" transform="translate({cs["cloud_x"]:.1f} {cs["cloud_y"]:.1f})" fill="{CLOUD_COLOUR}" opacity="{cs["cloud_a"]:.3f}"/>
<g transform="translate({tx:.2f} {ty:.2f}) scale({s:.5f}) rotate({v["level"]:.2f} {PIVOT[0]} {PIVOT[1]})">{dash}{leg_svg(v, "far", FAR, hip)}
<path d="{road_d(lv)}" fill="none" stroke="{BLUE}" stroke-width="29" stroke-linecap="round"/>{statics}
<circle cx="{hd[0]:.1f}" cy="{hd[1]:.1f}" r="44" fill="{BLUE}"/>
<line x1="{ta[0]:.1f}" y1="{ta[1]:.1f}" x2="{tb[0]:.1f}" y2="{tb[1]:.1f}" stroke="{BLUE}" stroke-width="85" stroke-linecap="round"/>
<polyline points="{sh[0]:.1f},{sh[1]:.1f} {e[0]:.1f},{e[1]:.1f} {hand[0]:.1f},{hand[1]:.1f}" fill="none" stroke="{BLUE}" stroke-width="39" stroke-linecap="round" stroke-linejoin="round"/>
{leg_svg(v, "near", BLUE, hip)}</g>
<circle cx="500" cy="500" r="333" fill="none" stroke="#333" stroke-width="2"/></svg>'''
        f = os.path.join(tmp, "f.svg"); open(f, "w").write(svg)
        subprocess.run(["rsvg-convert", "-w", "360", "-h", "360", f, "-o", f + ".png"], check=True)
        frames.append(Image.open(f + ".png").convert("RGB"))
    frames[0].save(path, save_all=True, append_images=frames[1:], duration=33, loop=0)
    shutil.rmtree(tmp)

def pts_line(e): return [(float(e.get("x1")), float(e.get("y1"))), (float(e.get("x2")), float(e.get("y2")))]

# ---- write ---------------------------------------------------------------------------------
def write(path, text):
    with open(path, "w") as f: f.write(text)
    print("wrote", os.path.relpath(path, ROOT))

if __name__ == "__main__":
    write(os.path.join(RES, "ic_launcher_foreground.xml"), launcher(False))
    write(os.path.join(RES, "ic_launcher_monochrome.xml"), launcher(True))
    write(os.path.join(RES, "splash_icon.xml"), animation("splash"))
    write(os.path.join(RES, "about_anim.xml"), animation("about"))
    write(os.path.join(RES, "about_icon.xml"), about_icon())
    if shutil.which("rsvg-convert"):
        png = os.path.join(ROOT, "docs", "icon.png")
        subprocess.run(["rsvg-convert", "-w", "512", "-h", "512", SVG, "-o", png], check=True)
        print("wrote", os.path.relpath(png, ROOT))
    else:
        print("rsvg-convert not found: docs/icon.png not made")
    if "--preview" in sys.argv:
        preview(sys.argv[sys.argv.index("--preview") + 1])
