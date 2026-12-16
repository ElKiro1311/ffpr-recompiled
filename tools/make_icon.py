#!/usr/bin/env python3
"""Draw the app's icon: a crystal in pixels, on a night sky. Writes the adaptive icon (Android 8 and later).

    python tools/make_icon.py [docs/icon.png]      (the picture needs Pillow)
"""
import pathlib
import sys

RES = pathlib.Path(__file__).resolve().parent.parent / "android/app/src/main/res"
PIXEL = 2.5                     # dp; the icon has 108, and its middle 66 are always seen
TOP, LEFT, RIGHT, BOTTOM = (0, -11), (-6, -4), (6, -4), (0, 11)
A, B = (-2, -3), (3, -3)        # the front face, above
LEFT2, RIGHT2, A2, B2 = (-6, 4), (6, 4), (-2, 5), (3, 5)
FACES = [                       # light comes from the upper left
    ((TOP, LEFT, A), "#8fe9ff"), ((TOP, A, B), "#e4fbff"), ((TOP, B, RIGHT), "#4fb4f2"),
    ((LEFT, A, A2, LEFT2), "#56c4f7"), ((A, B, B2, A2), "#a6eeff"), ((B, RIGHT, RIGHT2, B2), "#2f7fd6"),
    ((LEFT2, A2, BOTTOM), "#3a93e0"), ((A2, B2, BOTTOM), "#66cbf8"), ((B2, RIGHT2, BOTTOM), "#2458ad"),
]
EDGE, SHINE = "#0b1c4a", "#ffffff"
STARS = [(-11, -8, "#8aa4ff"), (9, -10, "#c9d5ff"), (-9, 8, "#5f78d8"), (11, 5, "#8aa4ff"), (-13, 1, "#42559f"), (8, 10, "#5f78d8")]


def inside(face, x, y):
    """Is the point in this convex face? (its corners may go round either way)"""
    signs = [(x2 - x1) * (y - y1) - (y2 - y1) * (x - x1) for (x1, y1), (x2, y2) in zip(face, face[1:] + face[:1])]
    return all(s >= 0 for s in signs) or all(s <= 0 for s in signs)


def crystal():
    """{(column, row): colour}"""
    cells = {}
    for row in range(-13, 13):
        for column in range(-9, 9):
            for face, colour in FACES:
                if inside(face, column + .5, row + .5):
                    cells[column, row] = colour
                    break
    edge = {(c + dc, r + dr) for c, r in cells for dc, dr in ((1, 0), (-1, 0), (0, 1), (0, -1))} - cells.keys()
    cells.update((cell, EDGE) for cell in edge)
    cells.update(((c, r), SHINE) for c, r in ((-4, -3), (-4, -2), (-3, -4)))
    return cells


def runs(cells):
    """Join the neighbours of the same colour in each row: {colour: [(column, row, width)]}"""
    out = {}
    for (column, row), colour in sorted(cells.items(), key=lambda c: (c[0][1], c[0][0])):
        line = out.setdefault(colour, [])
        if line and line[-1][1] == row and line[-1][0] + line[-1][2] == column:
            line[-1] = (line[-1][0], row, line[-1][2] + 1)
        else:
            line.append((column, row, 1))
    return out


def vector(body):
    return ('<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by tools/make_icon.py -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"\n'
            '    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n'
            f'{body}</vector>\n')


def paths(cells):
    out = ""
    for colour, line in runs(cells).items():
        data = "".join(f"M{54 + c * PIXEL:g},{54 + r * PIXEL:g}h{w * PIXEL:g}v{PIXEL:g}h-{w * PIXEL:g}z" for c, r, w in line)
        out += f'    <path android:fillColor="{colour}" android:pathData="{data}" />\n'
    return out


def main():
    sky = ('    <path android:pathData="M0,0h108v108h-108z">\n        <aapt:attr name="android:fillColor">\n'
           '            <gradient android:type="radial" android:centerX="54" android:centerY="50" android:gradientRadius="66"\n'
           '                android:startColor="#34479c" android:endColor="#0a0f2a" />\n        </aapt:attr>\n    </path>\n')
    stars = {(c, r): colour for c, r, colour in STARS}
    for name, text in {
        "drawable/ic_launcher_background.xml": vector(sky + paths(stars)),
        "drawable/ic_launcher_foreground.xml": vector(paths(crystal())),
        "mipmap-anydpi-v26/ic_launcher.xml": '<?xml version="1.0" encoding="utf-8"?>\n'
            '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '    <background android:drawable="@drawable/ic_launcher_background" />\n'
            '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n</adaptive-icon>\n',
    }.items():
        path = RES / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")
    if len(sys.argv) > 1:
        from PIL import Image, ImageDraw
        scale, size = 8, 72             # launchers show the middle 72 dp
        image = Image.new("RGBA", (size * scale, size * scale))
        ends = (0x34, 0x47, 0x9c), (0x0a, 0x0f, 0x2a)
        for y in range(image.height):
            for x in range(image.width):
                d = min(1, ((x / scale - 36) ** 2 + (y / scale - 32) ** 2) ** .5 / 66)
                image.putpixel((x, y), tuple(round(a + (b - a) * d) for a, b in zip(*ends)) + (255,))
        draw = ImageDraw.Draw(image)
        for (c, r), colour in [*stars.items(), *crystal().items()]:
            x, y = (36 + c * PIXEL) * scale, (36 + r * PIXEL) * scale
            draw.rectangle((x, y, x + PIXEL * scale - 1, y + PIXEL * scale - 1), fill=colour)
        mask = Image.new("L", image.size)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, image.width - 1, image.height - 1), image.width // 5, fill=255)
        image.putalpha(mask)
        image.resize((288, 288), Image.LANCZOS).save(sys.argv[1], optimize=True)


if __name__ == "__main__":
    main()
