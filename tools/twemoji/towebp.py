import sys, os
from PIL import Image
src, dst = sys.argv[1], sys.argv[2]
tot = 0
for f in os.listdir(src):
    im = Image.open(os.path.join(src, f)).convert('RGBA')
    if im.size[0] < 160: im = im.resize((160, 160), Image.LANCZOS)
    o = os.path.join(dst, f[:-4] + '.webp')
    im.save(o, 'WEBP', lossless=True, quality=100, method=6)
    tot += os.path.getsize(o)
print(len(os.listdir(dst)), tot)
