import os
from PIL import Image, ImageDraw
src = Image.open('icon.png').convert('RGBA')
base = 'android/app/src/main/res'
leg = {'mdpi': 48, 'hdpi': 72, 'xhdpi': 96, 'xxhdpi': 144, 'xxxhdpi': 192}
fg = {'mdpi': 108, 'hdpi': 162, 'xhdpi': 216, 'xxhdpi': 324, 'xxxhdpi': 432}
for d in leg:
    p = f'{base}/mipmap-{d}'
    os.makedirs(p, exist_ok=True)
    s = leg[d]
    im = src.resize((s, s), Image.LANCZOS)
    im.save(p + '/ic_launcher.png')
    m = Image.new('L', (s, s), 0)
    ImageDraw.Draw(m).ellipse((0, 0, s - 1, s - 1), fill=255)
    r = Image.new('RGBA', (s, s), (0, 0, 0, 0))
    r.paste(im, (0, 0), m)
    r.save(p + '/ic_launcher_round.png')
    f = fg[d]
    c = Image.new('RGBA', (f, f), (255, 255, 255, 255))
    k = int(f * 0.62)
    c.paste(src.resize((k, k), Image.LANCZOS), ((f - k) // 2, (f - k) // 2))
    c.save(p + '/ic_launcher_foreground.png')
print('icones gerados')
