#!/usr/bin/env python3
"""
Builds turnip's built-in art from openly licensed npm packages (all MIT):
  emoji-datasource            emoji names, categories and order
  @lobehub/fluent-emoji-3d    Fluent Emoji 3D (turnip 0.5 emoji; since 0.6 the emoji pictures come from
                              tools/twemoji, run it after this script to swap them in)
  @lobehub/fluent-emoji-anim-1..4   animated Fluent Emoji, used for the built-in sticker packs
Usage: npm pack those packages, unpack each into <src>/<name>/package, then
  python3 tools/build_art.py <src> app/src/main/assets server/builtin-stickers.json
"""
import json, os, shutil, sys
from PIL import Image

src, out, server_list = sys.argv[1], sys.argv[2], sys.argv[3]
meta = json.load(open(os.path.join(src, 'ed/package/emoji.json')))
f3d = os.path.join(src, 'f3d/package/assets')
have3d = {f[:-5] for f in os.listdir(f3d)}
anim = {}
for n in (1, 2, 3, 4):
    d = os.path.join(src, f'a{n}/package/assets')
    for f in os.listdir(d): anim[f[:-5]] = os.path.join(d, f)

def keys(e):
    for k in (e['unified'].lower(), (e.get('non_qualified') or '').lower()):
        if k: yield k

# ---- emoji set ----
edir = os.path.join(out, 'emoji'); shutil.rmtree(edir, ignore_errors=True); os.makedirs(edir)
rows = []
def add_emoji(unified, nq, name, cat, order):
    for k in (unified.lower(), (nq or '').lower()):
        if k and k in have3d:
            shutil.copy(os.path.join(f3d, k + '.webp'), os.path.join(edir, k + '.webp'))
            rows.append(f"{unified.lower()}\t{k}\t{name}\t{cat}\t{order}")
            return True
    return False
for e in meta:
    if e['category'] == 'Component': continue
    if not add_emoji(e['unified'], e.get('non_qualified'), e['short_name'], e['category'], e['sort_order']): continue
    for v in (e.get('skin_variations') or {}).values():
        add_emoji(v['unified'], v.get('non_qualified'), e['short_name'], '', e['sort_order'])
open(os.path.join(out, 'emoji.tsv'), 'w').write('\n'.join(rows) + '\n')

# ---- sticker packs (animated only) ----
PACKS = [
    ('faces', 'turnip faces', [('Smileys & Emotion', s) for s in ['face-smiling', 'face-affection', 'face-tongue', 'face-hand', 'face-neutral-skeptical', 'face-sleepy', 'face-unwell', 'face-hat', 'face-glasses', 'face-concerned', 'face-negative', 'face-costume', 'cat-face', 'monkey-face']], 44),
    ('animals', 'critters', [('Animals & Nature', s) for s in ['animal-mammal', 'animal-bird', 'animal-marine', 'animal-bug', 'animal-reptile', 'animal-amphibian']], 30),
    ('food', 'snack time', [('Food & Drink', s) for s in ['food-fruit', 'food-vegetable', 'food-prepared', 'food-sweet', 'food-asian', 'drink']], 24),
    ('love', 'hearts and hands', [('Smileys & Emotion', 'heart'), ('Smileys & Emotion', 'emotion'), ('People & Body', 'hands'), ('People & Body', 'hand-fingers-closed'), ('People & Body', 'hand-fingers-open'), ('People & Body', 'hand-fingers-partial')], 26),
    ('party', 'party and play', [('Activities', s) for s in ['event', 'award-medal', 'game', 'sport']], 20),
    ('sky', 'sky and space', [('Travel & Places', 'sky & weather'), ('Travel & Places', 'transport-air')], 14),
]
sdir = os.path.join(out, 'stickers'); shutil.rmtree(sdir, ignore_errors=True); os.makedirs(sdir)
index, ids = [], []
for pid, title, cats, cap in PACKS:
    os.makedirs(os.path.join(sdir, pid))
    items = []
    pool = sorted((e for e in meta if (e['category'], e['subcategory']) in cats), key=lambda e: e['sort_order'])
    for e in pool:
        if len(items) >= cap: break
        k = next((k for k in keys(e) if k in anim), None)
        if not k: continue
        im = Image.open(anim[k])
        if getattr(im, 'n_frames', 1) < 8: continue  # stickers here all move
        name = e['short_name'].replace('-', '_').replace('+', 'plus')[:24]
        shutil.copy(anim[k], os.path.join(sdir, pid, name + '.webp'))
        items.append({'id': f'{pid}/{name}', 'name': name.replace('_', ' ')})
        ids.append(f't:{pid}/{name}')
    index.append({'pack': pid, 'title': title, 'items': items})
json.dump(index, open(os.path.join(out, 'stickers.json'), 'w'), separators=(',', ':'))
json.dump(sorted(ids), open(server_list, 'w'), indent=0)
print('emoji', len(rows), 'stickers', len(ids))
