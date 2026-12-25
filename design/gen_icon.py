"""Generates the BrakeBol adaptive launcher icon (vector drawables) + an SVG/PNG preview.

Concept: a saffron speech bubble ("Bol" – the app speaks) holding a road-sign sharp-curve arrow ("Brake"),
with two sound waves, on a deep-teal background. Monochrome layer for Android 13 themed icons.
Run from the repo root:  python3 design/gen_icon.py   (PNG preview needs ImageMagick `convert`)
"""
import os
import subprocess

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "app", "src", "main", "res")
TEAL, TEAL2, SAFFRON, SAFFRON_D, CREAM, WHITE = "#0B4F5C", "#0F6474", "#F7A81B", "#E08E00", "#FFF8EC", "#FFFFFF"

# 108 x 108 grid; launcher safe zone = circle r=33 around (54,54)
BUBBLE = ("M36,30 H72 A12,12 0 0 1 84,42 V60 A12,12 0 0 1 72,72 H50 L37,82 L39.5,72 H36 "
          "A12,12 0 0 1 24,60 V42 A12,12 0 0 1 36,30 Z")
ARROW = "M44,65 V53 C44,46 48,42.5 55,42.5 H59"      # road-sign 'sharp curve' stroke
HEAD = "M57,35.5 L67.5,42.5 L57,49.5 Z"              # arrow head
WAVE1 = "M88,47 C90.5,50.5 90.5,57.5 88,61"
WAVE2 = "M93,43 C97.5,49.5 97.5,58.5 93,65"
BG_GLOW = "M54,54 m-50,0 a50,50 0 1,0 100,0 a50,50 0 1,0 -100,0"
ROAD_BAND = "M0,86 C30,74 70,98 108,84 V108 H0 Z"   # soft road band at the bottom of the background


def vec(paths, size=108, vp=108):
    head = (f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{size}dp" '
            f'android:height="{size}dp" android:viewportWidth="{vp}" android:viewportHeight="{vp}">')
    return "\n".join([head] + ["  " + p for p in paths] + ["</vector>\n"])


def fill(d, c):
    return f'<path android:fillColor="{c}" android:pathData="{d}"/>'


def stroke(d, c, w):
    return (f'<path android:strokeColor="{c}" android:strokeWidth="{w}" android:strokeLineCap="round" '
            f'android:strokeLineJoin="round" android:pathData="{d}"/>')


def group(paths, scale=0.82, dx=-4.0, dy=0.0):
    return ([f'<group android:pivotX="54" android:pivotY="54" android:scaleX="{scale}" android:scaleY="{scale}" '
             f'android:translateX="{dx}" android:translateY="{dy}">'] + paths + ['</group>'])


def write(rel, s):
    p = os.path.join(RES, rel)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    open(p, "w").write(s)


bg = [fill("M0,0h108v108h-108z", TEAL), fill(BG_GLOW, TEAL2), fill(ROAD_BAND, "#0A4651")]
fg_core = [fill(BUBBLE, SAFFRON), stroke(ARROW, TEAL, 6.5), fill(HEAD, TEAL),
           stroke(WAVE1, CREAM, 3.2), stroke(WAVE2, CREAM, 3.2)]

write("drawable/ic_launcher_background.xml", vec(bg))
write("drawable/ic_launcher_foreground.xml", vec(group(fg_core)))
# monochrome (themed icons use only alpha): bubble outline + arrow + waves
mono = vec(group([stroke(BUBBLE, WHITE, 4.5), stroke(ARROW, WHITE, 6.0), fill(HEAD, WHITE),
                   stroke(WAVE1, WHITE, 3.2), stroke(WAVE2, WHITE, 3.2)]))
write("drawable/ic_launcher_monochrome.xml", mono)
adaptive = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background"/>
    <foreground android:drawable="@drawable/ic_launcher_foreground"/>
    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>
</adaptive-icon>
'''
write("mipmap-anydpi-v26/ic_launcher.xml", adaptive)
write("mipmap-anydpi-v26/ic_launcher_round.xml", adaptive)
# full-colour icon for in-app use (about screen, onboarding)
write("drawable/ic_brand_full.xml", vec(
    [fill("M24,0h60a24,24 0 0,1 24,24v60a24,24 0 0,1 -24,24h-60a24,24 0 0,1 -24,-24v-60a24,24 0 0,1 24,-24z", TEAL),
     fill(BG_GLOW, TEAL2)] + group(fg_core, scale=0.92, dx=-3)))
# status-bar icon (24dp, white on transparent): bubble outline with the curve arrow
write("drawable/ic_stat_brakebol.xml", vec(
    ['<group android:scaleX="0.2222" android:scaleY="0.2222" android:translateX="0" android:translateY="0">'] +
    [stroke(BUBBLE, WHITE, 6), stroke(ARROW, WHITE, 6.5), fill(HEAD, WHITE), '</group>'], size=24, vp=24))


# ---------------------------------------------------------------- SVG / PNG preview
def sp(d, f="none", s="none", w=0):
    return f'<path d="{d}" fill="{f}" stroke="{s}" stroke-width="{w}" stroke-linecap="round" stroke-linejoin="round"/>'


def g(core, scale=0.82, dx=-4.0):
    return f'<g transform="translate({54 + dx},54) scale({scale}) translate(-54,-54)">{core}</g>'


bg_svg = sp("M0,0h108v108h-108z", TEAL) + sp(BG_GLOW, TEAL2) + sp(ROAD_BAND, "#0A4651")
fg_svg = (sp(BUBBLE, SAFFRON) + sp(ARROW, "none", TEAL, 6.5) + sp(HEAD, TEAL) +
          sp(WAVE1, "none", CREAM, 3.2) + sp(WAVE2, "none", CREAM, 3.2))
mono_svg = (sp(BUBBLE, "none", "#3D4A52", 4.5) + sp(ARROW, "none", "#3D4A52", 6.0) + sp(HEAD, "#3D4A52") +
            sp(WAVE1, "none", "#3D4A52", 3.2) + sp(WAVE2, "none", "#3D4A52", 3.2))
svg = f'''<svg xmlns="http://www.w3.org/2000/svg" width="1296" height="432" viewBox="0 0 324 108">
<defs>
 <clipPath id="sq"><rect x="0" y="0" width="108" height="108" rx="24"/></clipPath>
 <clipPath id="ci"><circle cx="54" cy="54" r="36"/></clipPath>
</defs>
<rect width="324" height="108" fill="#F4F6F8"/>
<g transform="translate(6,6) scale(0.888)"><g clip-path="url(#sq)">{bg_svg}{g(fg_svg)}</g></g>
<g transform="translate(108,0)"><g transform="translate(54,54) scale(1.33) translate(-54,-54)"><g clip-path="url(#ci)">{bg_svg}{g(fg_svg)}</g></g></g>
<g transform="translate(216,0)"><g transform="translate(54,54) scale(1.33) translate(-54,-54)"><g clip-path="url(#ci)"><rect width="108" height="108" fill="#C9D6DD"/>{g(mono_svg)}</g></g></g>
</svg>'''
svg_path = os.path.join(HERE, "icon_preview.svg")
open(svg_path, "w").write(svg)
try:
    subprocess.run(["convert", "-background", "none", "-density", "300", svg_path, os.path.join(HERE, "icon_preview.png")],
                   check=True)
    print("wrote icon_preview.png")
except Exception as e:  # ImageMagick missing – the SVG preview is still written
    print("PNG preview skipped:", e)
