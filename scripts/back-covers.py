"""Finds a checked back cover for each album in the music folder and hands them to Roon Shield.

Roon serves one picture per album, the front. Backs come from the Cover Art Archive (which labels
its scans) and Discogs (which doesn't: a release's pictures are a front and then "the rest" -
back, labels, discs, inner sleeves, in any order and any way up). Telling which of those is the
back of the sleeve, and whether it is the right way up, means looking at them, so each album's
candidates are shown to Claude, which picks the back (or says there isn't one) and says how far
to turn it. The chosen picture is turned, sized and saved, and the album's entry in the list of
local albums (written by local-albums.ps1) is marked with its file - or with "" for "looked,
none" - which is where the app reads it (roon/LocalAlbums.kt, wiki/BackCoverService.kt).

Each album is looked at once; the answers are kept in a state file next to the list, so a daily
run only costs anything for albums added since the last one.

    python scripts/back-covers.py --limit 12          # try it on a dozen albums
    python scripts/back-covers.py                     # everything not yet looked at
    python scripts/back-covers.py --no-push           # don't send to the Shield
    python scripts/back-covers.py --recheck "Funeral" # look again at albums matching a title

Needs `pip install anthropic pillow`, a Discogs token (`discogs.token` in local.properties) and
Anthropic credentials (the environment, or `anthropic.api_key` in local.properties for the
unattended run).
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

import anthropic
from PIL import Image

USER_AGENT = "RoonShield/0.1 (Android TV remote; personal use)"
REMOTE_DIR = "/sdcard/Android/data/com.roonshield/files"
MIN_SCORE = 85            # MusicBrainz's own confidence in a search hit
MAX_CANDIDATES = 6        # pictures shown to the model per album
VIEW_SIDE = 768           # their longest side, as shown
SAVE_SIDE = 600           # the saved cover's longest side
SPACING = 1.1             # seconds between requests to MusicBrainz, and to Discogs

SYSTEM = """You are checking pictures of a record release to find the back cover of its sleeve.

You are given the album's artist and title, its front cover for reference (when there is one), and \
numbered candidate pictures taken from public discography sites. The candidates are unlabelled: \
they may be the back of the sleeve or case, but also discs, record labels, inner sleeves, booklet \
pages, obi strips, spines, stickers, a second copy of the front cover, or a photo of the whole \
package.

Pick the one candidate that is the outside back of the sleeve, jewel-case inlay or digipak for \
this album: what you would see if you turned the record over. A back cover usually carries a \
track listing, credits, a barcode or label logos, but some are plain artwork. Do not pick a disc, \
a label, an inner sleeve, a booklet page, a gatefold spread, or another front cover. If two \
candidates are both the back cover, pick the cleaner, squarer, better lit one. If none of them is \
the back cover, answer 0. Prefer answering 0 to guessing. A candidate may be lying on its side or \
upside down; that does not count against it."""

ANSWER_SCHEMA = {
    "type": "object",
    "properties": {
        "back_candidate": {"type": "integer", "description": "Number of the candidate that is the back cover, or 0 if none is."},
        "reason": {"type": "string", "description": "One short sentence."},
    },
    "required": ["back_candidate", "reason"],
    "additionalProperties": False,
}

# Which way up a scan is. Asked outright ("how far must this be turned?") a small model mostly
# answers "it's fine" to a picture on its side; shown the picture all four ways and asked which
# one reads properly, it gets it right, so that is how it is asked.
UPRIGHT_SCHEMA = {
    "type": "object",
    "properties": {
        "upright": {"type": "integer", "enum": [1, 2, 3, 4]},
        "reason": {"type": "string", "description": "One short sentence."},
    },
    "required": ["upright", "reason"],
    "additionalProperties": False,
}
TURNS = (0, 90, 180, 270)  # degrees clockwise, in the order the four pictures are shown


# ---- names -------------------------------------------------------------------------------------

def norm(text: str) -> str:
    """Lower-cased, accents folded, punctuation dropped: "Sigur Rós" and "sigur ros" agree."""
    text = unicodedata.normalize("NFD", text or "")
    text = "".join(c for c in text if unicodedata.category(c) != "Mn").lower()
    return re.sub(r"[^\w]+", " ", text, flags=re.UNICODE).replace("_", " ").strip()


def is_various(name: str) -> bool:
    return norm(name) in ("various artists", "various")


def album_names(entry: dict) -> tuple[str, str]:
    """The artist and title to look an album up by: its tags where it has them (the list puts
    the folder's names first and the tags after), without the year the folder name carries."""
    titles = entry.get("titles") or [""]
    artists = entry.get("artists") or [""]
    return artists[0], clean_title(titles[-1])


def clean_title(title: str) -> str:
    """A title without what a folder name adds to it: a year in brackets after, a year (and a
    number within the year) before."""
    title = re.sub(r"\s*\((19|20)\d\d\)\s*$", "", title)
    return re.sub(r"^(19|20)\d\d(-\d+)?\s+-\s+", "", title).strip()


def title_variants(entry: dict) -> list[str]:
    """Every distinct way the album is named, the tags' way first."""
    seen: list[str] = []
    for title in reversed(entry.get("titles") or []):
        title = clean_title(title)
        if title and norm(title) not in [norm(s) for s in seen]:
            seen.append(title)
    return seen


def state_key(entry: dict) -> str:
    return "|".join(entry.get("artists") or []) + "||" + "|".join(entry.get("titles") or [])


# ---- fetching ----------------------------------------------------------------------------------

class Paced:
    """GETs to one host, spaced out."""

    def __init__(self, headers: dict[str, str] | None = None, spacing: float = SPACING):
        self.headers = {"User-Agent": USER_AGENT, **(headers or {})}
        self.spacing = spacing
        self.last = 0.0

    def get(self, url: str, params: dict[str, str] | None = None) -> bytes | None:
        """The body; None for "not found"; an exception for anything else that isn't OK."""
        if params:
            url += "?" + urllib.parse.urlencode(params)
        wait = self.last + self.spacing - time.monotonic()
        if wait > 0:
            time.sleep(wait)
        try:
            for attempt in range(4):
                try:
                    with urllib.request.urlopen(urllib.request.Request(url, headers=self.headers), timeout=30) as response:
                        return response.read()
                except urllib.error.HTTPError as e:
                    if e.code == 404:
                        return None
                    if e.code in (429, 502, 503, 504) and attempt < 3:
                        time.sleep(5 * (attempt + 1))
                        continue
                    raise
        finally:
            self.last = time.monotonic()
        return None

    def json(self, url: str, params: dict[str, str] | None = None) -> dict:
        body = self.get(url, params)
        return json.loads(body) if body else {}


def archive_back(mb: Paced, images: Paced, artist: str, title: str) -> bytes | None:
    """The Cover Art Archive's "Back" scan for the album's earliest release that has one."""
    def phrase(s: str) -> str:
        return '"' + s.replace('"', " ").replace("\\", " ").strip() + '"'

    query = f"releasegroup:{phrase(title)}"
    if artist and not is_various(artist):
        query += f" AND artist:{phrase(artist)}"
    groups = mb.json("https://musicbrainz.org/ws/2/release-group/", {"query": query, "limit": "8", "fmt": "json"}).get("release-groups", [])
    wanted, by = norm(title), (norm(artist) if artist and not is_various(artist) else "")
    group = next(
        (g for g in groups
         if g.get("score", 0) >= MIN_SCORE and norm(g.get("title", "")) == wanted
         and (not by or any(by == c or by in c or c in by for c in (norm(a.get("name", "")) for a in g.get("artist-credit", []))))),
        None,
    )
    if not group:
        return None
    releases = mb.json("https://musicbrainz.org/ws/2/release", {"release-group": group["id"], "limit": "100", "fmt": "json"}).get("releases", [])
    with_back = [r for r in releases if (r.get("cover-art-archive") or {}).get("back") is True]
    if not with_back:
        return None
    release = min(with_back, key=lambda r: r.get("date") or "9999")
    return images.get(f"https://coverartarchive.org/release/{release['id']}/back-500")


def discogs_pictures(discogs: Paced, artist: str, title: str) -> tuple[str | None, list[str]]:
    """The front picture's address and the addresses of the rest, off the album's Discogs master
    entry or failing that the first releases of it that have any."""
    def search(kind: str) -> list[str]:
        params = {"type": kind, "release_title": title, "per_page": "15"}
        if artist and not is_various(artist):
            params["artist"] = artist
        wanted, by = norm(title), (norm(artist) if artist and not is_various(artist) else "")
        ids = []
        for result in discogs.json("https://api.discogs.com/database/search", params).get("results", []):
            full = result.get("title", "")
            credit, _, name = full.partition(" - ")
            credit = norm(re.sub(r"\s*\(\d+\)|\*", "", credit))
            if norm(name) == wanted and (not by or by == credit or by in credit or (credit and credit in by)):
                ids.append(str(result["id"]))
        return ids

    def pictures(path: str) -> tuple[str | None, list[str]]:
        images = discogs.json(f"https://api.discogs.com/{path}").get("images", [])
        front = next((i.get("uri") for i in images if i.get("type") == "primary"), None)
        return front, [i["uri"] for i in images if i.get("type") == "secondary" and i.get("uri")]

    for master in search("master")[:1]:
        front, rest = pictures(f"masters/{master}")
        if rest:
            return front, rest
    front = None
    for release in search("release")[:3]:
        front, rest = pictures(f"releases/{release}")
        if rest:
            return front, rest
    return front, []


# ---- looking -----------------------------------------------------------------------------------

def as_view(data: bytes) -> dict | None:
    """A picture as an image block for the model, shrunk to what it needs to judge by."""
    try:
        image = Image.open(io.BytesIO(data)).convert("RGB")
    except Exception:
        return None
    image.thumbnail((VIEW_SIDE, VIEW_SIDE))
    out = io.BytesIO()
    image.save(out, "JPEG", quality=85)
    return {"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": base64.standard_b64encode(out.getvalue()).decode("ascii")}}


class Refused(Exception):
    pass


def answer_to(client: anthropic.Anthropic, model: str, effort: str, system: str | None, content: list[dict], schema: dict, spent: dict) -> dict:
    """One question to the model, answered as JSON in the shape of [schema]."""
    request = dict(
        model=model,
        max_tokens=16000,
        output_config={"effort": effort, "format": {"type": "json_schema", "schema": schema}},
        messages=[{"role": "user", "content": content}],
    )
    if system:
        request["system"] = system
    if "haiku" in model:
        response = client.messages.create(**request)
    else:
        # If the model's safety checks decline a request (a sleeve can show anything), the API
        # passes it to a fallback model inside the same call instead of just stopping. Haiku
        # has no such fallback: a decline there is simply asked again on a later run.
        response = client.beta.messages.create(**request, betas=["server-side-fallback-2026-07-01"], fallbacks="default")
    spent["input"] += response.usage.input_tokens
    spent["output"] += response.usage.output_tokens
    if response.stop_reason == "refusal":
        raise Refused(getattr(response.stop_details, "category", None) or "refused")
    if response.stop_reason == "max_tokens":
        raise RuntimeError("the answer was cut off")
    return json.loads(next(block.text for block in response.content if block.type == "text"))


def upright_turn(client: anthropic.Anthropic, model: str, effort: str, image: Image.Image, spent: dict) -> int:
    """Degrees clockwise [image] must be turned for its text to read upright."""
    content: list[dict] = [{"type": "text", "text": "The same picture of a record's back cover, turned four ways."}]
    for number, turn in enumerate(TURNS, start=1):
        out = io.BytesIO()
        view = image.rotate(-turn, expand=True)  # PIL turns anticlockwise
        view.thumbnail((640, 640))
        view.save(out, "JPEG", quality=85)
        content += [
            {"type": "text", "text": f"Picture {number}:"},
            {"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": base64.standard_b64encode(out.getvalue()).decode("ascii")}},
        ]
    content.append({"type": "text", "text": "In which picture does the main text (track listing, credits) read upright, left to right, as printed for reading? Read a few words in each to check. If there is no text to go by, answer 1."})
    return TURNS[answer_to(client, model, effort, None, content, UPRIGHT_SCHEMA, spent)["upright"] - 1]


def ask(client: anthropic.Anthropic, model: str, effort: str, artist: str, title: str, front: bytes | None, candidates: list[bytes], spent: dict) -> dict:
    content: list[dict] = [{"type": "text", "text": f"Album: {title}\nArtist: {artist or 'Various Artists'}"}]
    front_view = as_view(front) if front else None
    if front_view:
        content += [{"type": "text", "text": "Front cover, for reference:"}, front_view]
    for number, data in enumerate(candidates, start=1):
        content += [{"type": "text", "text": f"Candidate {number}:"}, as_view(data)]
    content.append({"type": "text", "text": "Which candidate is the back cover?"})
    return answer_to(client, model, effort, SYSTEM, content, ANSWER_SCHEMA, spent)


def look_up(entry: dict, client: anthropic.Anthropic, args, hosts: dict[str, Paced], covers: Path, spent: dict) -> dict:
    """One album's answer for the state file: {"back": file name or ""} plus how it was reached."""
    artist, title = album_names(entry)
    labelled: list[tuple[str, bytes]] = []
    front_url, rest = None, []
    # Under each of its names in turn, until one of them turns something up.
    for title in title_variants(entry):
        archive = archive_back(hosts["mb"], hosts["images"], artist, title)
        if archive:
            labelled.append(("archive", archive))
        if hosts.get("discogs"):
            front_url, rest = discogs_pictures(hosts["discogs"], artist, title)
        if labelled or rest:
            break
    for url in rest[: MAX_CANDIDATES - len(labelled)]:
        data = hosts["images"].get(url)
        if data and as_view(data):
            labelled.append(("discogs", data))
    labelled = [(source, data) for source, data in labelled if as_view(data)]
    if not labelled:
        return {"back": "", "why": "no pictures found"}
    front = hosts["images"].get(front_url) if front_url else None
    answer = ask(client, args.model, args.effort, artist, title, front, [data for _, data in labelled], spent)
    pick = answer["back_candidate"]
    if not 1 <= pick <= len(labelled):
        return {"back": "", "why": answer["reason"], "candidates": len(labelled)}
    source, data = labelled[pick - 1]
    image = Image.open(io.BytesIO(data)).convert("RGB")
    turn = upright_turn(client, args.model, args.effort, image, spent)
    if turn:
        image = image.rotate(-turn, expand=True)  # PIL turns anticlockwise
    image.thumbnail((SAVE_SIDE, SAVE_SIDE))
    name = hashlib.sha1(state_key(entry).encode("utf-8")).hexdigest()[:16] + ".jpg"
    image.save(covers / name, "JPEG", quality=88)
    return {"back": name, "source": source, "turned": turn, "why": answer["reason"], "candidates": len(labelled)}


# ---- the run -----------------------------------------------------------------------------------

def properties(path: Path) -> dict[str, str]:
    if not path.is_file():
        return {}
    pairs = (line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines() if "=" in line and not line.lstrip().startswith("#"))
    return {key.strip(): value.strip() for key, value in pairs}


def push(args, manifest: Path, covers: Path, names: list[str]) -> None:
    if Path(args.adb_key).is_file() and not os.environ.get("ADB_VENDOR_KEYS"):
        os.environ["ADB_VENDOR_KEYS"] = args.adb_key
    device = f"{args.shield_ip}:5555"

    def adb(*command: str) -> None:
        subprocess.run([args.adb, "-s", device, *command], check=True, capture_output=True)

    subprocess.run([args.adb, "connect", device], check=True, capture_output=True)
    adb("shell", f"mkdir -p {REMOTE_DIR}/backcovers")
    for name in names:
        adb("push", str(covers / name), f"{REMOTE_DIR}/backcovers/{name}")
    # The list last, and by renaming, so the app never reads half of it or a name it hasn't got.
    adb("push", str(manifest), f"{REMOTE_DIR}/local-albums.json.tmp")
    adb("shell", f"mv {REMOTE_DIR}/local-albums.json.tmp {REMOTE_DIR}/local-albums.json")
    print(f"Pushed {len(names)} covers and the list to {device}.")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--manifest", default=r"C:\Services\roon-shield\local-albums.json")
    parser.add_argument("--properties", default=str(Path(__file__).resolve().parent.parent / "local.properties"))
    parser.add_argument("--model", default="claude-opus-5-5")
    parser.add_argument("--effort", default="low", choices=["low", "medium", "high", "xhigh", "max"])
    parser.add_argument("--limit", type=int, default=0, help="look at no more than this many albums this run")
    parser.add_argument("--only", default="", help='look only at albums whose "artist - title" matches this regular expression')
    parser.add_argument("--recheck", default="", help="look again at albums whose title contains this")
    parser.add_argument("--no-push", action="store_true")
    parser.add_argument("--push-all", action="store_true", help="send every cover on file, not just this run's (after reinstalling the app)")
    parser.add_argument("--shield-ip", default="192.168.50.195")
    parser.add_argument("--adb", default=r"C:\Android\platform-tools\adb.exe")
    parser.add_argument("--adb-key", default=r"C:\Services\adb\adbkey")
    args = parser.parse_args()

    manifest_path = Path(args.manifest)
    manifest = json.loads(manifest_path.read_text(encoding="utf-8-sig"))
    covers = manifest_path.parent / "backcovers"
    covers.mkdir(parents=True, exist_ok=True)
    state_path = manifest_path.parent / "back-covers-state.json"
    state: dict[str, dict] = json.loads(state_path.read_text(encoding="utf-8")) if state_path.is_file() else {}

    settings = properties(Path(args.properties))
    key = settings.get("anthropic.api_key")
    client = anthropic.Anthropic(api_key=key) if key else anthropic.Anthropic()
    token = settings.get("discogs.token") or os.environ.get("DISCOGS_TOKEN", "")
    hosts = {"mb": Paced(), "images": Paced(spacing=0.0)}  # the picture hosts need no pacing
    if token:
        hosts["discogs"] = Paced({"Authorization": f"Discogs token={token}"})
    else:
        print("No Discogs token: only the Cover Art Archive will be asked.")

    # One run at a time: two would both be writing the state file and paying for the same albums.
    lock = manifest_path.parent / "back-covers.lock"
    try:
        handle = os.open(lock, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
        os.write(handle, str(os.getpid()).encode())
        os.close(handle)
    except FileExistsError:
        if time.time() - lock.stat().st_mtime < 24 * 3600:
            print(f"Another run seems to be under way ({lock}); not starting a second.")
            return 0
        lock.write_text(str(os.getpid()))  # left behind by a run that died: take it over
    try:
        return run(args, manifest, manifest_path, covers, state, state_path, client, hosts)
    finally:
        lock.unlink(missing_ok=True)


def run(args, manifest: dict, manifest_path: Path, covers: Path, state: dict, state_path: Path, client: anthropic.Anthropic, hosts: dict) -> int:
    recheck = norm(args.recheck)
    todo = [e for e in manifest["albums"] if state_key(e) not in state or (recheck and any(recheck in norm(t) for t in e.get("titles", [])))]
    if args.only:
        only = re.compile(args.only, re.IGNORECASE)
        todo = [e for e in todo if only.search(" - ".join(album_names(e)))]
    if args.limit:
        todo = todo[: args.limit]
    print(f"{len(manifest['albums'])} albums listed, {len(todo)} to look at.")

    spent = {"input": 0, "output": 0}
    new_files: list[str] = []

    def publish() -> None:
        """Write what is known so far into the list and send it, with any covers not yet sent."""
        for entry in manifest["albums"]:
            answer = state.get(state_key(entry))
            if answer is not None:
                entry["back"] = answer["back"]
            else:
                entry.pop("back", None)
        manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
        if args.no_push:
            return
        everything = sorted({a["back"] for a in state.values() if a["back"] and (covers / a["back"]).is_file()})
        try:
            push(args, manifest_path, covers, everything if args.push_all else list(new_files))
            new_files.clear()
            args.push_all = False
        except (subprocess.CalledProcessError, OSError) as e:
            print(f"Could not send to the Shield ({e}); will try again later in the run.")

    for number, entry in enumerate(todo, start=1):
        artist, title = album_names(entry)
        try:
            result = look_up(entry, client, args, hosts, covers, spent)
        except Refused as e:
            print(f"[{number}/{len(todo)}] {artist} - {title}: declined ({e}); will ask again next run")
            continue
        except anthropic.AuthenticationError:
            print("Anthropic credentials were not accepted. Stopping.")
            return 2
        except anthropic.RateLimitError:
            print("Rate limited by the Claude API. Stopping; run again later to carry on.")
            break
        except (anthropic.APIStatusError, anthropic.APIConnectionError, urllib.error.URLError, OSError, RuntimeError, ValueError) as e:
            print(f"[{number}/{len(todo)}] {artist} - {title}: failed ({e}); will try again next run")
            continue
        state[state_key(entry)] = result
        if result["back"]:
            new_files.append(result["back"])
        turned = f", turned {result['turned']}°" if result.get("turned") else ""
        print(f"[{number}/{len(todo)}] {artist} - {title}: " + (f"{result['source']}{turned}" if result["back"] else "none") + f" ({result.get('why', '')})")
        state_path.write_text(json.dumps(state, ensure_ascii=False, indent=1), encoding="utf-8")
        if number % 100 == 0:
            publish()

    publish()
    found = sum(1 for a in state.values() if a["back"])
    print(f"Back covers so far: {found} found, {len(state) - found} none, {len(manifest['albums']) - len(state)} not looked at.")
    print(f"Tokens this run: {spent['input']:,} in, {spent['output']:,} out.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
