#!/usr/bin/env python3
"""finish.py <raw.png> <out.png> <crop_top_px>: crop the status bar, enforce Play's size rules."""
import sys
from PIL import Image

src, dest, top = sys.argv[1], sys.argv[2], int(sys.argv[3])
img = Image.open(src).convert("RGB")
w, h = img.size
img = img.crop((0, top, w, h))
w, h = img.size
assert 320 <= min(w, h) and max(w, h) <= 3840, (w, h)
assert max(w, h) <= 2 * min(w, h), (w, h)
img.save(dest, optimize=True)
print(dest.rsplit("/", 1)[-1], f"{w}x{h}")
