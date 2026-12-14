#!/usr/bin/env python3
"""Seeds the throwaway store-demo Jellyfin through its stock API.

Phases (each idempotent):
  setup   startup wizard, server name, the three libraries with every internet fetcher off
  scan    library refresh, waits for it to finish
  state   watch progress, played and favourite flags from seed.json

Usage: python3 -I seed_server.py [setup|scan|state|all]
The account password lives in $STORE_DEMO_ROOT/credentials.json, outside the repo.
"""

import json
import os
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = Path(os.environ.get("STORE_DEMO_ROOT", HERE / "../../../store-demo-media")).resolve()
BASE = os.environ.get("STORE_DEMO_URL", "http://localhost:8096")
SERVER_NAME = "Jellyboost Demo"
USER_NAME = "alex"
CLIENT = 'MediaBrowser Client="store-demo-seed", Device="seed", DeviceId="store-demo-seed", Version="1.0"'

LOCAL_IMAGE_FETCHERS = ["Screen Grabber", "Embedded Image Extractor"]
LIBRARIES = [
    ("Movies", "movies", "/media/Movies", ["Movie"]),
    ("Shows", "tvshows", "/media/Shows", ["Series", "Season", "Episode"]),
    ("Music", "music", "/media/Music", ["MusicArtist", "MusicAlbum", "Audio"]),
]


def request(method, path, body=None, token=None, query=None):
    url = BASE + path
    if query:
        url += "?" + urllib.parse.urlencode(query, doseq=True)
    data = json.dumps(body).encode() if body is not None else None
    auth = CLIENT + (f', Token="{token}"' if token else "")
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", auth)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=60) as resp:
        raw = resp.read()
        return json.loads(raw) if raw else None


def wait_for_server():
    for _ in range(90):
        try:
            info = request("GET", "/System/Info/Public")
            if info and "Version" in info:
                return info
        except (urllib.error.URLError, json.JSONDecodeError, ConnectionError):
            pass
        time.sleep(2)
    sys.exit("server never came up")


def credentials():
    path = ROOT / "credentials.json"
    if path.exists():
        return json.loads(path.read_text())
    creds = {"user": USER_NAME, "password": secrets.token_urlsafe(12)}
    path.write_text(json.dumps(creds))
    path.chmod(0o600)
    return creds


def login(creds):
    res = request("POST", "/Users/AuthenticateByName", {"Username": creds["user"], "Pw": creds["password"]})
    return res["AccessToken"], res["User"]["Id"]


def library_options(item_types):
    return {
        "Enabled": True,
        "EnableRealtimeMonitor": False,
        "EnableInternetProviders": False,
        "SaveLocalMetadata": False,
        "EnableEmbeddedTitles": False,
        "EnableEmbeddedEpisodeInfos": False,
        "EnableChapterImageExtraction": True,
        "ExtractChapterImagesDuringLibraryScan": True,
        "EnableTrickplayImageExtraction": True,
        "ExtractTrickplayImagesDuringLibraryScan": True,
        "EnableAutomaticSeriesGrouping": False,
        "AutomaticallyAddToCollection": False,
        "MetadataSavers": [],
        "DisabledLocalMetadataReaders": [],
        "LocalMetadataReaderOrder": ["Nfo"],
        "TypeOptions": [
            {"Type": t, "MetadataFetchers": [], "MetadataFetcherOrder": [], "ImageFetchers": LOCAL_IMAGE_FETCHERS,
             "ImageFetcherOrder": LOCAL_IMAGE_FETCHERS, "ImageOptions": []}
            for t in item_types
        ],
    }


def setup():
    wait_for_server()
    creds = credentials()
    public = request("GET", "/System/Info/Public")
    if not public.get("StartupWizardCompleted"):
        request("POST", "/Startup/Configuration",
                {"UICulture": "en-US", "MetadataCountryCode": "US", "PreferredMetadataLanguage": "en"})
        request("GET", "/Startup/User")
        request("POST", "/Startup/User", {"Name": creds["user"], "Password": creds["password"]})
        request("POST", "/Startup/RemoteAccess", {"EnableRemoteAccess": True, "EnableAutomaticPortMapping": False})
        request("POST", "/Startup/Complete")
    token, _ = login(creds)

    config = request("GET", "/System/Configuration", token=token)
    config["ServerName"] = SERVER_NAME
    config["QuickConnectAvailable"] = False
    config["EnableMetrics"] = False
    request("POST", "/System/Configuration", config, token=token)

    existing = {f["Name"] for f in request("GET", "/Library/VirtualFolders", token=token)}
    for name, ctype, path, types in LIBRARIES:
        if name in existing:
            continue
        request("POST", "/Library/VirtualFolders",
                {"LibraryOptions": library_options(types)},
                token=token,
                query={"name": name, "collectionType": ctype, "paths": [path], "refreshLibrary": "false"})
    print("setup done:", SERVER_NAME, "libraries:", [lib[0] for lib in LIBRARIES])


def wait_for_tasks(token):
    time.sleep(5)
    while True:
        tasks = request("GET", "/ScheduledTasks", token=token)
        running = [t for t in tasks if t.get("State") == "Running"]
        if not running:
            break
        print("running:", ", ".join(f'{t["Name"]} {t.get("CurrentProgressPercentage", 0):.0f}%' for t in running))
        time.sleep(15)


def scan():
    token, _ = login(credentials())
    request("POST", "/Library/Refresh", token=token)
    wait_for_tasks(token)
    for task in request("GET", "/ScheduledTasks", token=token):
        if task["Key"] in ("RefreshChapterImages", "RefreshTrickplayImages"):
            request("POST", f"/ScheduledTasks/Running/{task['Id']}", token=token)
    wait_for_tasks(token)
    print("scan done")


def find_item(token, user_id, name, kind):
    res = request("GET", "/Items", token=token, query={
        "userId": user_id, "recursive": "true", "searchTerm": name, "includeItemTypes": kind, "fields": "RunTimeTicks",
    })
    for item in res["Items"]:
        if item["Name"].lower() == name.lower():
            return item
    sys.exit(f"not found: {kind} {name!r}")


def find_episode(token, user_id, series, season, episode):
    series_item = find_item(token, user_id, series, "Series")
    res = request("GET", f"/Shows/{series_item['Id']}/Episodes", token=token,
                  query={"userId": user_id, "season": season, "fields": "RunTimeTicks"})
    for item in res["Items"]:
        if item.get("IndexNumber") == episode:
            return item
    sys.exit(f"not found: {series} S{season}E{episode}")


def state():
    token, user_id = login(credentials())
    seed = json.loads((HERE / "seed.json").read_text())
    now = datetime.now(timezone.utc)
    for i, entry in enumerate(seed.get("resume", [])):
        if "series" in entry:
            item = find_episode(token, user_id, entry["series"], entry["season"], entry["episode"])
        else:
            item = find_item(token, user_id, entry["title"], "Movie")
        ticks = int(item["RunTimeTicks"] * entry["fraction"])
        stamp = (now - timedelta(hours=i + 1)).strftime("%Y-%m-%dT%H:%M:%S.0000000Z")
        request("POST", f"/UserItems/{item['Id']}/UserData", token=token, query={"userId": user_id},
                body={"PlaybackPositionTicks": ticks, "Played": False, "LastPlayedDate": stamp})
    for entry in seed.get("played", []):
        if "series" in entry:
            item = find_episode(token, user_id, entry["series"], entry["season"], entry["episode"])
        else:
            item = find_item(token, user_id, entry["title"], "Movie")
        stamp = (now - timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%S.0000000Z")
        request("POST", f"/UserItems/{item['Id']}/UserData", token=token, query={"userId": user_id},
                body={"Played": True, "PlaybackPositionTicks": 0, "LastPlayedDate": stamp})
    for entry in seed.get("favorites", []):
        item = find_item(token, user_id, entry["name"], entry["type"])
        request("POST", f"/UserFavoriteItems/{item['Id']}", token=token, query={"userId": user_id})
    print("state done")


if __name__ == "__main__":
    phase = sys.argv[1] if len(sys.argv) > 1 else "all"
    if phase in ("setup", "all"):
        setup()
    if phase in ("scan", "all"):
        scan()
    if phase in ("state", "all"):
        state()
