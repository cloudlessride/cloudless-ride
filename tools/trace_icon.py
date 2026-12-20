# Traces docs/icon-design.jpg into the launcher icon paths (white wheels, blue rider/frame/road).
# Usage: python3 tools/trace_icon.py [bike_radius_dp=31] [image] > paths.json  (needs opencv-python, numpy)
# Paste the two paths into res/drawable/ic_launcher_foreground.xml and ic_launcher_monochrome.xml.
import cv2, numpy as np, sys, json
R_BIKE = float(sys.argv[1]) if len(sys.argv) > 1 else 31.0
img = cv2.imread(sys.argv[2] if len(sys.argv) > 2 else 'docs/icon-design.jpg')
b, g, r = [img[:,:,i].astype(int) for i in range(3)]
white = ((np.minimum(np.minimum(r,g),b) > 150) & (np.abs(b-r) < 40)).astype(np.uint8)*255
blue  = ((b > 120) & (b - r > 40)).astype(np.uint8)*255
k = np.ones((5,5), np.uint8)
conts = {}
for name, m in (('white', white), ('blue', blue)):
    m = cv2.morphologyEx(m, cv2.MORPH_OPEN, k); m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, k)
    cs, _ = cv2.findContours(m, cv2.RETR_CCOMP, cv2.CHAIN_APPROX_NONE)
    conts[name] = [c for c in cs if cv2.contourArea(c) >= 400]
# The road: the widest blue shape.
road = max(conts['blue'], key=lambda c: cv2.boundingRect(c)[2])
bike_pts = np.vstack([c[:, 0, :] for n in conts for c in conts[n] if c is not road]).astype(np.float32)
(cx, cy), rad = cv2.minEnclosingCircle(bike_pts)
S = R_BIKE / rad
print(f"bike circle r {rad:.0f}px -> {R_BIKE} dp, scale {S:.5f}", file=sys.stderr)
def path(cs):
    parts = []
    for c in cs:
        a = cv2.approxPolyDP(c, 2.0, True)[:, 0, :]
        parts.append("M" + " L".join(f"{54+(x-cx)*S:.2f},{54+(y-cy)*S:.2f}" for x, y in a) + " Z")
    return " ".join(parts)
out = {'white': path(conts['white']), 'blue': path(conts['blue'])}
json.dump(out, sys.stdout, indent=1)
# How far the road runs past the 72 dp visible circle
rp = road[:, 0, :].astype(float)
d = np.hypot(54 + (rp[:,0]-cx)*S - 54, 54 + (rp[:,1]-cy)*S - 54)
print(f"road reaches {d.max():.1f} dp from centre (visible circle 36, viewport edge 54)", file=sys.stderr)
