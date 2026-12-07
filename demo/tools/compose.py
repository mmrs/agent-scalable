"""Lays a desktop and a phone capture side by side in rounded, shadowed frames, top aligned.

Usage: compose.py <desktop.png> <phone.png> <out.png> <report|console>
console: 40 px margins and gap, 1790 px wide. report: 48 px side margins, a 56 px gap, a "DESKTOP · 1280 PX" /
"PHONE · 390 PX" label above each frame, 1822 px wide. CSS px, captures at 2x.
"""
import sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

desktop, phone, out, kind = sys.argv[1:5]
S = 2
d, p = Image.open(desktop).convert('RGB'), Image.open(phone).convert('RGB')
if kind == 'report':
    bg, side, gap, top, bottom, radius = (230, 233, 239), 48, 56, 74, 71, 14
else:
    bg, side, gap, top, bottom, radius = (233, 236, 243), 40, 40, 40, 40, 22
height = (top + bottom) * S + max(d.height, p.height)
canvas = Image.new('RGB', ((2 * side + gap) * S + d.width + p.width, height), bg)


def frame(img, x):
    mask = Image.new('L', img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, img.width - 1, img.height - 1), radius * S, fill=255)
    shadow = Image.new('L', canvas.size, 0)
    shadow.paste(Image.new('L', img.size, 70), (x, top * S + 8 * S), mask)
    shadow = shadow.filter(ImageFilter.GaussianBlur(14 * S))
    canvas.paste(Image.new('RGB', canvas.size, (60, 70, 95)), (0, 0), shadow)
    canvas.paste(img, (x, top * S), mask)


frame(d, side * S)
frame(p, (side + gap) * S + d.width)
if kind == 'report':
    draw = ImageDraw.Draw(canvas)
    font = ImageFont.truetype('/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf', 11 * S)
    for text, x in (('DESKTOP · 1280 PX', side * S), ('PHONE · 390 PX', (side + gap) * S + d.width)):
        for ch in text:
            draw.text((x, (top - 28) * S), ch, font=font, fill=(110, 120, 140))
            x += draw.textlength(ch, font=font) + 1.1 * S
canvas.save(out, optimize=True)
print(out, canvas.size)
