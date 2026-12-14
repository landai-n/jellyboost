#!/usr/bin/env python3
"""Builds the store-demo library from media.json: download, verify, re-encode, lay out for Jellyfin.

Everything lands in $STORE_DEMO_ROOT (default: beside env.sh, outside the repo):
  raw/    downloads as fetched, kept so re-encodes never re-download
  media/  Movies/<Title (Year)>/, Shows/<Series>/Season NN/, Music/<Artist>/<Album>/

Imagery is only ever the works' own: the listed poster/cover when it shares the work's licence,
otherwise frames grabbed from the video. NFOs carry no <actor>, so no person images are fetched.
A missing sha256 is pinned into media.json on first fetch and verified on every later run.

Usage: python3 -I fetch_media.py [--only <substring>] [--jobs N]
"""

import argparse
import concurrent.futures
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import urllib.parse
from pathlib import Path
from xml.sax.saxutils import escape

HERE = Path(__file__).resolve().parent
ROOT = Path(os.environ.get("STORE_DEMO_ROOT", HERE / "../../../store-demo-media")).resolve()
RAW = ROOT / "raw"
MEDIA = ROOT / "media"
MANIFEST = HERE / "media.json"
FFMPEG = shutil.which("ffmpeg") or "/opt/homebrew/bin/ffmpeg"
FFPROBE = shutil.which("ffprobe") or "/opt/homebrew/bin/ffprobe"
UA = "store-demo-fetch/1.0"

pin_lock = threading.Lock()


def safe(name):
    return re.sub(r'[<>:"/\\|?*]', "", name).strip().rstrip(".")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def download(url, entry=None, key="sha256"):
    suffix = Path(urllib.parse.urlparse(url).path).suffix or ".bin"
    dest = RAW / (hashlib.sha1(url.encode()).hexdigest()[:16] + suffix)
    if not dest.exists():
        tmp = dest.with_suffix(dest.suffix + ".part")
        subprocess.run(["curl", "-fsSL", "--retry", "4", "--retry-all-errors", "-C", "-", "-A", UA,
                        "-o", str(tmp), url], check=True)
        tmp.rename(dest)
    if entry is not None:
        digest = sha256(dest)
        with pin_lock:
            pinned = entry.get(key)
            if pinned and pinned != digest:
                raise RuntimeError(f"sha256 mismatch for {url}")
            entry[key] = digest
    return dest


def run(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)


def probe(path):
    out = subprocess.run([FFPROBE, "-v", "error", "-print_format", "json", "-show_streams", "-show_format", str(path)],
                         check=True, capture_output=True, text=True).stdout
    return json.loads(out)


TONEMAP = ("zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=hable:desat=0,"
           "zscale=t=bt709:m=bt709:r=tv,format=yuv420p")


def is_hdr(path):
    video = next(s for s in probe(path)["streams"] if s["codec_type"] == "video")
    return video.get("color_transfer") in ("smpte2084", "arib-std-b67")


def encode_video(src, dest, hd, chapters=None):
    if dest.exists():
        return
    height = 1080 if hd else 480
    bitrate = "4500k" if hd else "900k"
    tmp = dest.with_name(dest.stem + ".tmp" + dest.suffix)
    args = [FFMPEG, "-y", "-i", str(src)]
    if chapters:
        meta = dest.with_suffix(".chapters.txt")
        duration = float(probe(src)["format"]["duration"])
        lines = [";FFMETADATA1"]
        marks = chapters + [[duration, None]]
        for (start, name), (end, _) in zip(marks, marks[1:]):
            lines += ["[CHAPTER]", "TIMEBASE=1/1000", f"START={int(start * 1000)}", f"END={int(end * 1000)}",
                      f"title={name}"]
        meta.write_text("\n".join(lines) + "\n")
        args += ["-i", str(meta), "-map_metadata", "1", "-map_chapters", "1"]
    vf = f"scale=-2:'min({height},ih)'"
    if is_hdr(src):
        vf = TONEMAP + "," + vf
    args += ["-map", "0:v:0", "-map", "0:a?", "-vf", vf,
             "-c:v", "h264_videotoolbox", "-b:v", bitrate, "-profile:v", "high", "-pix_fmt", "yuv420p",
             "-c:a", "aac", "-b:a", "160k", "-ac", "2", "-sn", "-movflags", "+faststart", str(tmp)]
    run(*args)
    tmp.rename(dest)
    if chapters:
        dest.with_suffix(".chapters.txt").unlink(missing_ok=True)


def grab_frame(video, dest, at_fraction=None, at_seconds=None):
    if dest.exists():
        return
    duration = float(probe(video)["format"]["duration"])
    t = at_seconds if at_seconds is not None else duration * (at_fraction or 0.3)
    vf = (TONEMAP + ",") if is_hdr(video) else ""
    run(FFMPEG, "-y", "-ss", f"{t:.2f}", "-i", str(video), "-frames:v", "1",
        "-vf", vf + "scale=-2:'min(1440,ih)'", "-q:v", "2", str(dest))


def best_frame(video, dest, samples=12):
    """The brightest, most colourful of evenly spaced frames: a random cut of a film is often a dark one."""
    from PIL import Image, ImageStat

    if dest.exists():
        return
    best, best_score = None, -1.0
    for i in range(samples):
        candidate = dest.with_name(f".{dest.stem}-{i}.jpg")
        grab_frame(video, candidate, at_fraction=0.08 + 0.84 * i / (samples - 1))
        hsv = Image.open(candidate).convert("HSV").resize((160, 90))
        _, sat, val = ImageStat.Stat(hsv).mean
        _, _, val_spread = ImageStat.Stat(hsv).stddev
        score = val * (0.6 + sat / 255) * (0.5 + val_spread / 128)
        if score > best_score:
            best, best_score = candidate, score
    best.rename(dest)
    for leftover in dest.parent.glob(f".{dest.stem}-*.jpg"):
        leftover.unlink()


POSTER_FONT = "/System/Library/Fonts/Avenir Next.ttc"


def make_poster(image, dest, title, focus_x=0.5):
    """A 2:3 poster from a wide still: crop around focus_x, title set over a bottom gradient."""
    from PIL import Image, ImageDraw, ImageFont

    img = trim_letterbox(Image.open(image).convert("RGB"))
    w, h = img.size
    if w / h < 0.75:
        img.save(dest, quality=92)
        return
    cw = int(h * 2 / 3)
    left = min(max(int(w * focus_x - cw / 2), 0), w - cw)
    img = img.crop((left, 0, left + cw, h)).resize((1000, 1500), Image.LANCZOS)
    shade = Image.new("L", (1, 1500))
    for y in range(1500):
        shade.putpixel((0, y), int(max(0, (y - 900) / 600) ** 1.4 * 235))
    black = Image.new("RGB", img.size, (8, 8, 12))
    img = Image.composite(black, img, shade.resize(img.size))
    draw = ImageDraw.Draw(img)
    size = 132
    while size > 48:
        font = ImageFont.truetype(POSTER_FONT, size, index=2)
        lines = wrap(draw, title.upper(), font, 880)
        if len(lines) <= 2:
            break
        size -= 8
    y = 1500 - 90 - len(lines) * int(size * 1.08)
    for line in lines:
        lw = draw.textlength(line, font=font)
        draw.text(((1000 - lw) / 2, y), line, font=font, fill=(245, 245, 245))
        y += int(size * 1.08)
    img.save(dest, quality=92)


def trim_letterbox(img):
    from PIL import ImageStat

    w, h = img.size
    gray = img.convert("L")
    rows = [ImageStat.Stat(gray.crop((0, y, w, y + 1))).mean[0] for y in range(h)]
    top = next((y for y in range(h) if rows[y] > 18), 0)
    bottom = next((y for y in range(h - 1, -1, -1) if rows[y] > 18), h - 1)
    return img.crop((0, top, w, bottom + 1)) if bottom - top > h * 0.5 else img


def wrap(draw, text, font, width):
    lines, current = [], ""
    for word in text.split():
        candidate = f"{current} {word}".strip()
        if draw.textlength(candidate, font=font) <= width or not current:
            current = candidate
        else:
            lines.append(current)
            current = word
    return lines + [current]


def save_image(url, entry, key, dest):
    if dest.exists() or not url:
        return dest.exists()
    src = download(url, entry, key)
    run(FFMPEG, "-y", "-i", str(src), "-q:v", "2", str(dest))
    return True


def poster_for(entry, title, folder, video, key="poster_sha256"):
    dest = folder / "poster.jpg"
    if dest.exists():
        return
    still = folder / ".poster-source.jpg"
    if entry.get("poster_from") == "frames":
        best_frame(video, still)
    elif not (entry.get("poster_url") and entry.get("poster_licence_same", True)
              and save_image(entry["poster_url"], entry, key, still)):
        grab_frame(video, still, at_fraction=entry.get("poster_at", 0.2))
    make_poster(still, dest, title, entry.get("poster_focus_x", 0.5))
    still.unlink()


def nfo(root_tag, fields):
    body = [f"<{root_tag}>"]
    for tag, value in fields:
        if value is None or value == "":
            continue
        body.append(f"  <{tag}>{escape(str(value))}</{tag}>")
    body.append(f"  <lockdata>true</lockdata>")
    body.append(f"</{root_tag}>")
    return "\n".join(body) + "\n"


def movie(entry):
    folder = MEDIA / "Movies" / f"{safe(entry['title'])} ({entry['year']})"
    folder.mkdir(parents=True, exist_ok=True)
    base = folder / f"{safe(entry['title'])} ({entry['year']})"
    video = base.with_suffix(".mp4")
    src = download(entry["video_url"], entry)
    encode_video(src, video, entry.get("keep_hd", False), entry.get("chapters"))
    for sub in entry.get("subtitles", []):
        ext = Path(urllib.parse.urlparse(sub["url"]).path).suffix or ".srt"
        dest = folder / f"{base.name}.{sub['lang']}{ext}"
        if not dest.exists():
            shutil.copy(download(sub["url"]), dest)
    poster_for(entry, entry["title"], folder, src)
    if entry.get("backdrop_seconds") is not None:
        grab_frame(src, folder / "backdrop.jpg", at_seconds=entry["backdrop_seconds"])
    else:
        best_frame(src, folder / "backdrop.jpg")
    fields = [("title", entry["title"]), ("year", entry["year"]), ("plot", entry.get("overview")),
              ("runtime", entry.get("runtime_min")), ("studio", entry.get("author"))]
    fields += [("genre", g) for g in entry.get("genres", [])]
    if entry.get("rating"):
        fields.append(("mpaa", entry["rating"]))
    (base.with_suffix(".nfo")).write_text(nfo("movie", fields))
    return entry["title"]


def show(entry):
    folder = MEDIA / "Shows" / safe(entry["series"])
    folder.mkdir(parents=True, exist_ok=True)
    first_video = None
    for ep in entry["episodes"]:
        season_dir = folder / f"Season {ep['season']:02d}"
        season_dir.mkdir(exist_ok=True)
        base = season_dir / f"{safe(entry['series'])} S{ep['season']:02d}E{ep['episode']:02d} - {safe(ep['title'])}"
        video = base.with_suffix(".mp4")
        src = download(ep["video_url"], ep)
        encode_video(src, video, ep.get("keep_hd", False))
        first_video = first_video or src
        if not (ep.get("thumb_url") and save_image(ep["thumb_url"], ep, "thumb_sha256", base.with_name(base.name + "-thumb.jpg"))):
            grab_frame(src, base.with_name(base.name + "-thumb.jpg"), at_fraction=ep.get("thumb_at", 0.3))
        base.with_suffix(".nfo").write_text(nfo("episodedetails", [
            ("title", ep["title"]), ("season", ep["season"]), ("episode", ep["episode"]),
            ("plot", ep.get("overview")), ("aired", ep.get("aired") or (f"{ep['year']}-01-01" if ep.get("year") else None)),
            ("runtime", ep.get("runtime_min")),
        ]))
    poster_for(entry, entry["series"], folder, first_video)
    best_frame(first_video, folder / "backdrop.jpg")
    fields = [("title", entry["series"]), ("year", entry.get("year")), ("plot", entry.get("overview")),
              ("studio", entry.get("author"))]
    fields += [("genre", g) for g in entry.get("genres", [])]
    (folder / "tvshow.nfo").write_text(nfo("tvshow", fields))
    return entry["series"]


def album(entry):
    folder = MEDIA / "Music" / safe(entry["artist"]) / safe(entry["album"])
    folder.mkdir(parents=True, exist_ok=True)
    for track in entry["tracks"]:
        dest = folder / f"{track['n']:02d} - {safe(track['title'])}.mp3"
        if dest.exists():
            continue
        src = download(track["url"], track)
        tmp = dest.with_name(dest.stem + ".tmp.mp3")
        run(FFMPEG, "-y", "-i", str(src), "-map", "0:a:0", "-map_metadata", "-1", "-c:a", "libmp3lame", "-b:a", "192k",
            "-metadata", f"title={track['title']}", "-metadata", f"artist={track.get('artist', entry['artist'])}",
            "-metadata", f"album_artist={entry['artist']}", "-metadata", f"album={entry['album']}",
            "-metadata", f"track={track['n']}/{len(entry['tracks'])}",
            "-metadata", f"date={entry.get('year') or ''}", "-metadata", f"genre={';'.join(entry.get('genres', []))}",
            "-id3v2_version", "3", str(tmp))
        tmp.rename(dest)
        if track.get("lyrics_lrc"):
            dest.with_suffix(".lrc").write_text(track["lyrics_lrc"])
    if entry.get("cover_url") and entry.get("cover_licence_same", True):
        save_image(entry["cover_url"], entry, "cover_sha256", folder / "folder.jpg")
    return f"{entry['artist']} — {entry['album']}"


ATTRIBUTION = HERE / "../../docs/store/assets/ATTRIBUTION.md"


def write_attribution(manifest):
    def line(title, author, entry):
        return f"- **{title}** — {author}. [{entry['licence']}]({entry['licence_url']}), source: <{entry['source_page']}>"

    out = ["# Attribution", "",
           "The Play listing screenshots show the Jellyboost app playing a demo library made only of openly",
           "licensed works. Posters for works without a portrait poster are adaptations: a crop of a frame",
           "or still from the work itself, with its title set over it. Library and seeding tools:",
           "`scripts/store-screenshots/`.", "", "## Films", ""]
    out += [line(e["title"], e["author"], e) for e in sorted(manifest.get("movies", []), key=lambda e: e["title"])]
    out += ["", "## Series", ""]
    out += [line(e["series"], e["author"], e) for e in sorted(manifest.get("shows", []), key=lambda e: e["series"])]
    out += ["", "## Music", ""]
    out += [line(f"{e['album']}", e["artist"], e) for e in sorted(manifest.get("albums", []), key=lambda e: (e["artist"], e["album"]))]
    ATTRIBUTION.resolve().write_text("\n".join(out) + "\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--only", help="process only entries whose title contains this")
    parser.add_argument("--jobs", type=int, default=3)
    parser.add_argument("--manifest", type=Path, default=MANIFEST)
    args = parser.parse_args()
    RAW.mkdir(parents=True, exist_ok=True)
    manifest = json.loads(args.manifest.read_text())
    work = [(movie, e, e["title"]) for e in manifest.get("movies", [])]
    work += [(show, e, e["series"]) for e in manifest.get("shows", [])]
    work += [(album, e, f"{e['artist']} {e['album']}") for e in manifest.get("albums", [])]
    if args.only:
        work = [w for w in work if args.only.lower() in w[2].lower()]
    failures = []
    with concurrent.futures.ThreadPoolExecutor(args.jobs) as pool:
        futures = {pool.submit(fn, e): label for fn, e, label in work}
        for fut in concurrent.futures.as_completed(futures):
            label = futures[fut]
            try:
                print("ok  ", fut.result(), flush=True)
            except Exception as exc:  # noqa: BLE001 - report every failure, keep the rest going
                failures.append((label, exc))
                print("FAIL", label, "—", exc, flush=True)
    args.manifest.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
    if failures:
        sys.exit(f"{len(failures)} failed")
    if args.manifest == MANIFEST and not args.only:
        write_attribution(manifest)


if __name__ == "__main__":
    main()
