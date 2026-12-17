#!/usr/bin/env python3
"""Makes turnip's sound packs from scratch (no samples), so they're turnip's own. Needs numpy and ffmpeg.
Usage: python3 tools/make_sounds.py app/src/main/assets/sounds"""
import numpy as np, os, subprocess, sys, tempfile, wave
R = 44100
out = sys.argv[1]

def env(n, a=0.005, d=0.25):
    t = np.arange(n) / R
    e = np.minimum(1, t / a) * np.exp(-t / d)
    return e

def tone(f, dur, kind='sine', a=0.005, d=0.25, vib=0.0):
    n = int(R * dur); t = np.arange(n) / R
    ph = 2 * np.pi * f * t + vib * np.sin(2 * np.pi * 6 * t)
    if kind == 'sine': w = np.sin(ph)
    elif kind == 'marimba': w = np.sin(ph) + 0.35 * np.sin(4 * ph) * np.exp(-t / 0.03) + 0.15 * np.sin(10 * ph) * np.exp(-t / 0.01)
    elif kind == 'bell': w = np.sin(ph) + 0.5 * np.sin(2.76 * ph) * np.exp(-t / 0.4) + 0.25 * np.sin(5.4 * ph) * np.exp(-t / 0.15)
    elif kind == 'square': w = np.sign(np.sin(ph)) * 0.5
    elif kind == 'bubble':
        f2 = f * (1 + 1.2 * (1 - np.exp(-t / 0.04)))
        w = np.sin(2 * np.pi * np.cumsum(f2) / R)
    return w * env(n, a, d)

def seq(notes, kind, gap=0.09, d=0.25, total=None):
    length = total or (gap * len(notes) + d * 4)
    buf = np.zeros(int(R * length))
    for i, n in enumerate(notes):
        if n is None: continue
        f = 440 * 2 ** ((n - 69) / 12)
        s = tone(f, min(d * 5, length - i * gap), kind, d=d)
        st = int(i * gap * R); buf[st:st + len(s)] += s[:len(buf) - st]
    return buf

def save(path, x, loop_pad=0.0):
    x = x / max(1e-6, np.max(np.abs(x))) * 0.8
    if loop_pad: x = np.concatenate([x, np.zeros(int(R * loop_pad))])
    st = np.stack([x, np.roll(x, 90) * 0.92], axis=1)  # a little width
    with tempfile.NamedTemporaryFile(suffix='.wav', delete=False) as tf:
        w = wave.open(tf.name, 'wb'); w.setnchannels(2); w.setsampwidth(2); w.setframerate(R)
        w.writeframes((st * 32767).astype(np.int16).tobytes()); w.close()
        subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', '-i', tf.name, '-c:a', 'libvorbis', '-q:a', '6', path], check=True)
        os.unlink(tf.name)

PACKS = {
    # name: (kind, decay, notes per sound)
    'turnip':  ('marimba', 0.22, dict(message=[72, 79], mention=[72, 76, 79, 84], sent=[84], join=[67, 72, 76], leave=[76, 72, 67], popup=[79],
                                    call_end=[72, 67, 60], ring=[72, 76, 79, 76, 72, None, 72, 76, 79, 84, None, None, None, None])),
    'bubbles': ('bubble', 0.12, dict(message=[70], mention=[70, 75, 82], sent=[82], join=[63, 70], leave=[70, 63], popup=[75],
                                    call_end=[70, 63, 58], ring=[70, 75, 70, 75, 82, None, None, 70, 75, 70, 75, 82, None, None])),
    'retro':   ('square', 0.08, dict(message=[76, 81], mention=[69, 73, 76, 81], sent=[88], join=[64, 69, 76], leave=[76, 69, 64], popup=[81],
                                    call_end=[69, 64, 57], ring=[81, 76, 81, 76, 81, None, None, 81, 76, 81, 76, 81, None, None])),
    'chimes':  ('bell', 0.6, dict(message=[84, 91], mention=[79, 84, 88, 91], sent=[96], join=[79, 84, 88], leave=[88, 84, 79], popup=[91],
                                    call_end=[84, 79, 72], ring=[84, 88, 91, 96, None, None, None, 84, 88, 91, 96, None, None, None])),
}
for name, (kind, d, sounds) in PACKS.items():
    os.makedirs(os.path.join(out, name), exist_ok=True)
    for s, notes in sounds.items():
        gap = 0.16 if s == 'ring' else 0.09
        total = gap * len(notes) + 0.2 if s == 'ring' else None
        save(os.path.join(out, name, s + '.ogg'), seq(notes, kind, gap, d, total))
print('ok')
