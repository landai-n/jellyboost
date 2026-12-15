# Play listing screenshots

The Play listing screenshots (`docs/store/assets/{phone,tablet}/`) are captured from the
real app against a throwaway **stock** Jellyfin whose library holds only openly licensed
works (CC-BY, CC-BY-SA, CC0, Free Art License; no NC/ND). Every work that can appear in a
shot is credited in `docs/store/assets/ATTRIBUTION.md`.

Media, server config and the generated account password live outside the repo, beside
`env.sh`, in `store-demo-media/` (override with `STORE_DEMO_ROOT`).

## Regenerate

```bash
cd scripts/store-screenshots
python3 -I fetch_media.py            # download, verify sha256, re-encode, write NFOs and art
docker compose up -d                 # stock jellyfin/jellyfin:12.4, media mounted read-only
python3 -I seed_server.py all        # wizard, libraries (internet fetchers off), scan, watch state
```

Capture on the tablet in a throwaway Android user, so the everyday install and its downloads
are never touched:

1. `adb shell pm create-user "Store demo"`, mark it set up
   (`settings put --user <id> secure user_setup_complete 1`), `am switch-user <id>`, and
   `adb install --user <id>` the `play` debug APK.
2. `adb reverse tcp:8096 tcp:8096` and add the server as `localhost:8096`, so no address
   appears on screen. Sign in with the account in `store-demo-media/credentials.json`.
   The app's SDK needs server 12.0 or newer; an older image shows "Unsupported version".
3. Download a few titles so the badges and the Downloaded tab are real. To catch a
   download mid-flight, put a bandwidth-capped TCP proxy between the reverse port and the
   server and force-stop the app first (pooled connections bypass a proxy added later).
4. `source capture.sh`, then `demo_on`, `viewport phone|tablet`, and `shot <set> <name> [crop]`.
   `shot` crops the 70 px status bar (pass `0` for the full-screen player) and fails on a
   size Play would reject. Phone `04-series` is scrolled so the floating back/home buttons sit
   over empty space, which needs a taller crop: `wm size 1080x2045` and `shot phone 04-series 125`.
5. Restore: `am switch-user 0`, `pm remove-user <id>`, `adb reverse --remove tcp:8096`,
   reset rotation. `docker compose down`; the library stays on disk for the next refresh.

## Rules the content follows

- `media.json` is the only list of works: source page, licence URL, author, and the pinned
  sha256 of every file fetched.
- Images come from the works themselves (posters and covers under the same licence, or frames
  grabbed from the video). Every library has its metadata and image fetchers turned off,
  and NFOs carry no cast, so nothing comes in from TMDb or MusicBrainz.
- Overviews are our own words.
- Play rejects screenshots whose long side is more than twice the short side. The phone set
  is 1080×1920 (player 1920×1080); the tablet set is 2560×1530 once the status bar is
  cropped (player 2560×1600, downloads 1600×2490 in portrait).
- Covers and stills are reviewed by eye before they ship: an album whose art does not suit a
  store listing is removed from `media.json`, not cropped around.
