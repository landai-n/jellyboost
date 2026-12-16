#!/usr/bin/env python3
"""Stock-Jellyfin compatibility gate (governance rule 7, DECISIONS 2026-12-11).

The app must keep working against an unmodified Jellyfin server. Anything that
only a Jellyboost server answers is reachable through one seam, hidden from the
UI layers, and proven absent-not-broken on a stock server by a test.

Three rules over production Kotlin (`*/src/{main,oss,play,full}/**/*.kt`):

1. Containment — a `Jellyboost/` route or a `JellyboostDiscoverLive*` socket
   message name may appear only inside the seam package
   `core/network/src/main/kotlin/dev/jellyboost/core/network/jellyboost/`.
2. Isolation — `feature/*` and `player` never import the seam package; they
   see capability-gated repositories from `:data`, so a screen cannot call a
   fork-only route without passing the gate.
3. Stock proof — every route area the seam declares (`Jellyboost/<Area>/…`)
   is named in at least one unit test file ending `StockServerTest.kt`, the
   suite that drives each gated surface against a server answering 404.

Rule 3 checks that the proof exists, not that it is sufficient; sufficiency is
the adversarial review's job.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SEAM_DIR = "core/network/src/main/kotlin/dev/jellyboost/core/network/jellyboost/"
SEAM_PACKAGE = "dev.jellyboost.core.network.jellyboost"
UI_LAYERS = ("feature/", "player/")
SKIP_PARTS = {"build", ".gradle", ".git", ".claude", "node_modules"}

FORK_ONLY = re.compile(r"""["/]Jellyboost/|JellyboostDiscoverLive""")
ROUTE_AREA = re.compile(r"Jellyboost/([A-Z][A-Za-z]+)")
SEAM_IMPORT = re.compile(rf"^\s*import\s+{re.escape(SEAM_PACKAGE)}\b", re.MULTILINE)


# The distribution flavors' source sets (DECISIONS.md 2026-12-14) are production and test code too.
PRODUCTION_MARKERS = ("/src/main/", "/src/oss/", "/src/play/", "/src/full/")
TEST_MARKERS = ("/src/test/", "/src/testOss/", "/src/testPlay/", "/src/testFull/")


def kotlin_files(markers: tuple[str, ...]):
    for path in ROOT.rglob("*.kt"):
        rel = path.relative_to(ROOT).as_posix()
        if SKIP_PARTS.intersection(rel.split("/")):
            continue
        if any(marker in rel for marker in markers):
            yield rel, path.read_text(encoding="utf-8", errors="replace")


def main() -> int:
    failures = []
    areas = set()

    for rel, text in kotlin_files(PRODUCTION_MARKERS):
        in_seam = rel.startswith(SEAM_DIR)
        if in_seam:
            areas.update(ROUTE_AREA.findall(text))
        elif FORK_ONLY.search(text):
            line = text[: FORK_ONLY.search(text).start()].count("\n") + 1
            failures.append(
                f"{rel}:{line}: fork-only route or socket message outside the seam "
                f"({SEAM_DIR}) — call it through the capability-gated repository"
            )
        if rel.startswith(UI_LAYERS) and SEAM_IMPORT.search(text):
            failures.append(
                f"{rel}: imports {SEAM_PACKAGE} directly — UI layers must go through "
                f"a capability-gated repository in :data"
            )

    proven = set()
    for rel, text in kotlin_files(TEST_MARKERS):
        if rel.endswith("StockServerTest.kt"):
            proven.update(ROUTE_AREA.findall(text))
    for area in sorted(areas - proven):
        failures.append(
            f"route area Jellyboost/{area} has no stock-server proof — add a "
            f"*StockServerTest.kt that drives it against a 404 and asserts the "
            f"surface is absent without an error"
        )

    for f in failures:
        print(f"check_stock_compat: {f}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
