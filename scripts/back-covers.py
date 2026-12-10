"""Finds checked pictures of each album in the music folder - its back cover, its disc and
something from inside the case - and hands them to Roon Shield.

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
from PIL import Image, ImageChops, ImageDraw

USER_AGENT = "RoonShield/0.1 (Android TV remote; personal use)"
REMOTE_DIR = "/sdcard/Android/data/com.roonshield/files"
MIN_SCORE = 85            # MusicBrainz's own confidence in a search hit
MAX_CANDIDATES = 14       # pictures shown to the model per album
MAX_PAGES = 16            # booklet pages kept per album
VERSION = 3               # of what is looked for; albums answered under an older one are redone
VIEW_SIDE = 768           # their longest side, as shown
SAVE_SIDE = 600           # the saved cover's longest side
PAGE_SIDE = 1100          # a saved booklet page's: it is there to be read
# A page of a booklet may be a single leaf or a spread of two, or a tall insert.
PAGE_SHAPED = (0.4, 2.7)
SPACING = 1.1             # seconds between requests to MusicBrainz, and to Discogs
# A back cover is about square. A jewel-case inlay with its spines is a little off it (about
# 1.27 to 1, either way up); anything further off is something else laid out flat - a gatefold or
# digipak spread showing front and back side by side, a cassette card, a sticker, a DVD case.
SQUARISH = (0.73, 1.38)

SYSTEM = """You are sorting pictures of a record release.

You are given the album's artist and title, its front cover for reference (when there is one), and \
numbered candidate pictures taken from public discography sites. Most are unlabelled; a few carry \
a note of what the person who filed them called them, which is usually right. Among them there may \
be the back of the sleeve or case, the disc itself, record labels, inner sleeves, booklet pages, \
obi strips, spines, stickers, a second copy of the front cover, or a photo of the whole package. \
Any of them may be lying on its side or upside down; that does not count against it.

Answer three things, each with a candidate's number, or 0 if no candidate fits. Prefer answering 0 \
to guessing, and do not give the same candidate twice.

back_candidate: the outside back of the sleeve, jewel-case inlay or digipak for this album - what \
you would see if you turned the record over. It usually carries a track listing, credits, a barcode \
or label logos, but some are plain artwork. Not a disc, a label, an inner sleeve, a booklet page, a \
gatefold spread, or another front cover. If two candidates are both the back, pick the cleaner, \
squarer, better lit one.

disc_candidate: the disc itself, seen flat on from its printed side and filling most of the \
picture: a CD's printed face, or a vinyl record with its label. One disc only (the first, if there \
are several), and not a disc sitting in its tray or sleeve with other things in view.

booklet_candidate: something from inside the package to stand for the booklet - its cover or a \
page, an inner sleeve, an insert, the inside of a gatefold or digipak panel. One page or panel, \
about square. Not the front cover again, and not the back cover.

page_candidates: every candidate that is a page of the booklet or other printed matter from \
inside the package - booklet pages and two-page spreads, lyric sheets, inserts, inner sleeves, \
the inside of a gatefold - in the order you would turn through them, starting with the booklet's \
cover if it is there. Not discs, labels, the outside back, spines, stickers or the front cover. \
An empty list if there are none."""

ANSWER_SCHEMA = {
    "type": "object",
    "properties": {
        "back_candidate": {"type": "integer", "description": "Number of the candidate that is the back cover, or 0."},
        "disc_candidate": {"type": "integer", "description": "Number of the candidate that is the disc, or 0."},
        "booklet_candidate": {"type": "integer", "description": "Number of the candidate from inside the package, or 0."},
        "page_candidates": {"type": "array", "items": {"type": "integer"}, "description": "Numbers of the candidates that are booklet pages or inserts, in reading order."},
        "reason": {"type": "string", "description": "One short sentence."},
    },
    "required": ["back_candidate", "disc_candidate", "booklet_candidate", "page_candidates", "reason"],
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


# What the Cover Art Archive calls the kinds of picture wanted here.
ARCHIVE_KINDS = {"Back": "back", "Medium": "disc", "Booklet": "booklet"}


def archive_pictures(mb: Paced, images: Paced, artist: str, title: str) -> tuple[dict[str, bytes], list[bytes]]:
    """The Cover Art Archive's scans of the album's back, disc and booklet, by kind, and every
    scan it files as a page of the booklet or liner, in the order filed - off the album's earliest
    release that has a back scan (or failing that, more than a front)."""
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
        return {}, []
    releases = mb.json("https://musicbrainz.org/ws/2/release", {"release-group": group["id"], "limit": "100", "fmt": "json"}).get("releases", [])

    def earliest(test) -> dict | None:
        fitting = [r for r in releases if test(r.get("cover-art-archive") or {})]
        return min(fitting, key=lambda r: r.get("date") or "9999") if fitting else None

    release = earliest(lambda art: art.get("back") is True) or earliest(lambda art: art.get("count", 0) > 1)
    if not release:
        return {}, []
    body = images.get(f"https://coverartarchive.org/release/{release['id']}")
    found: dict[str, bytes] = {}
    pages: list[bytes] = []
    for picture in (json.loads(body) if body else {}).get("images", []):
        types = picture.get("types", [])
        thumbs = picture.get("thumbnails") or {}
        kind = next((ARCHIVE_KINDS[t] for t in types if t in ARCHIVE_KINDS), None)
        url = thumbs.get("500") or thumbs.get("large")
        if kind and url and kind not in found:
            data = images.get(url.replace("http://", "https://"))
            if data:
                found[kind] = data
        # Pages are for reading, so the bigger scan.
        big = thumbs.get("1200") or thumbs.get("500") or thumbs.get("large")
        if big and ("Booklet" in types or "Liner" in types) and len(pages) < MAX_PAGES:
            data = images.get(big.replace("http://", "https://"))
            if data and shaped(data, PAGE_SHAPED):
                pages.append(data)
    return found, pages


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

def shaped(data: bytes, within: tuple[float, float]) -> bool:
    """Whether a picture's width over its height is [within] the two bounds."""
    try:
        width, height = Image.open(io.BytesIO(data)).size
    except Exception:
        return False
    return within[0] <= width / height <= within[1]


def squarish(data: bytes) -> bool:
    """Whether a picture is near enough square to be one face of a sleeve or case."""
    return shaped(data, SQUARISH)


def squared(image: Image.Image) -> Image.Image:
    """[image] on a square ground of its own edge colour, so that a not-quite-square inlay is
    shown whole and undistorted on a square sleeve."""
    width, height = image.size
    if abs(width - height) <= 0.03 * max(width, height):
        return image
    side = max(width, height)
    edge = image.resize((1, 1), Image.BOX).getpixel((0, 0))
    ground = Image.new("RGB", (side, side), edge)
    ground.paste(image, ((side - width) // 2, (side - height) // 2))
    return ground


def cut_out(image: Image.Image) -> Image.Image | None:
    """A disc cut out of its scan: the disc alone, filling a square, with nothing round it - or
    None if the picture is not a disc on a plain ground (a photograph of one on a table, a label
    that fills the frame), which is left as it is.

    Most scans are a disc on the white of the scanner's lid. The ground is read off the corners;
    whatever differs from it is the disc, and that has to come out round."""
    picture = image.convert("RGB")
    width, height = picture.size
    patch = max(4, min(width, height) // 30)
    corners = [
        picture.crop(box).resize((1, 1), Image.BOX).getpixel((0, 0))
        for box in ((0, 0, patch, patch), (width - patch, 0, width, patch), (0, height - patch, patch, height), (width - patch, height - patch, width, height))
    ]
    ground = tuple(sorted(c[i] for c in corners)[1] for i in range(3))
    if max(abs(c[i] - ground[i]) for c in corners for i in range(3)) > 40:
        return None
    apart = ImageChops.difference(picture, Image.new("RGB", picture.size, ground)).convert("L").point(lambda v: 255 if v > 30 else 0)
    box = apart.getbbox()
    if not box:
        return None
    across, down = box[2] - box[0], box[3] - box[1]
    if min(across, down) < 0.5 * min(width, height) or abs(across - down) > 0.1 * max(across, down):
        return None
    side = max(across, down)
    left, top = round((box[0] + box[2] - side) / 2), round((box[1] + box[3] - side) / 2)
    disc = picture.crop((left, top, left + side, top + side)).resize((SAVE_SIDE, SAVE_SIDE), Image.LANCZOS)
    # (Drawn four times the size and brought down, for a smooth edge.)
    mask = Image.new("L", (SAVE_SIDE * 4, SAVE_SIDE * 4), 0)
    ImageDraw.Draw(mask).ellipse((10, 10, SAVE_SIDE * 4 - 10, SAVE_SIDE * 4 - 10), fill=255)
    disc.putalpha(mask.resize((SAVE_SIDE, SAVE_SIDE), Image.LANCZOS))
    return disc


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


def ask(client: anthropic.Anthropic, model: str, effort: str, artist: str, title: str, front: bytes | None, candidates: list[tuple[str, bytes]], spent: dict) -> dict:
    """[candidates] are (what it was filed as, or "", and the picture)."""
    content: list[dict] = [{"type": "text", "text": f"Album: {title}\nArtist: {artist or 'Various Artists'}"}]
    front_view = as_view(front) if front else None
    if front_view:
        content += [{"type": "text", "text": "Front cover, for reference:"}, front_view]
    for number, (filed, data) in enumerate(candidates, start=1):
        note = f" (filed as: {filed})" if filed else ""
        content += [{"type": "text", "text": f"Candidate {number}{note}:"}, as_view(data)]
    content.append({"type": "text", "text": "Which candidate is the back cover, which the disc, and which is from inside the package?"})
    return answer_to(client, model, effort, SYSTEM, content, ANSWER_SCHEMA, spent)


def look_up(entry: dict, client: anthropic.Anthropic, args, hosts: dict[str, Paced], covers: Path, spent: dict) -> dict:
    """One album's answer for the state file: the file names of its back cover, disc and booklet
    pictures ("" for each not found) and of its booklet's pages, and how they were reached."""
    artist, title = album_names(entry)
    candidates: list[tuple[str, str, bytes]] = []   # source, what it was filed as, picture
    filed_pages: list[bytes] = []
    front_url, rest = None, []
    # Under each of its names in turn, until one of them turns something up.
    for title in title_variants(entry):
        found, filed_pages = archive_pictures(hosts["mb"], hosts["images"], artist, title)
        for kind, data in found.items():
            if squarish(data):
                candidates.append(("archive", {"back": "back cover", "disc": "disc", "booklet": "booklet"}[kind], data))
        if hosts.get("discogs"):
            front_url, rest = discogs_pictures(hosts["discogs"], artist, title)
        if candidates or rest or filed_pages:
            break
    for url in rest[: MAX_CANDIDATES + 6]:  # a few spare, for the ones the wrong shape
        if len(candidates) >= MAX_CANDIDATES:
            break
        data = hosts["images"].get(url)
        # Anything page-shaped is shown: a spread is no back cover, but it may be a page.
        if data and shaped(data, PAGE_SHAPED):
            candidates.append(("discogs", "", data))
    candidates = [c for c in candidates if as_view(c[2])]
    result = {"v": VERSION, "back": "", "disc": "", "booklet": "", "pages": [], "candidates": len(candidates)}
    if not candidates and not filed_pages:
        return {**result, "why": "no pictures found"}
    stem = hashlib.sha1(state_key(entry).encode("utf-8")).hexdigest()[:16]
    picked_pages: list[bytes] = []
    if candidates:
        front = hosts["images"].get(front_url) if front_url else None
        answer = ask(client, args.model, args.effort, artist, title, front, [(filed, data) for _, filed, data in candidates], spent)
        result["why"] = answer["reason"]
        taken: set[int] = set()
        for kind, suffix in (("back", ""), ("disc", "-disc"), ("booklet", "-booklet")):
            pick = answer[f"{kind}_candidate"]
            # One face of the sleeve or case is square, whatever the model made of a spread.
            if not 1 <= pick <= len(candidates) or pick in taken or not squarish(candidates[pick - 1][2]):
                continue
            taken.add(pick)
            source, _, data = candidates[pick - 1]
            image = Image.open(io.BytesIO(data)).convert("RGB")
            if kind != "disc":  # a disc has no right way up worth a question
                turn = upright_turn(client, args.model, args.effort, image, spent)
                if turn:
                    image = image.rotate(-turn, expand=True)  # PIL turns anticlockwise
                    result[f"{kind}_turned"] = turn
            disc = cut_out(image) if kind == "disc" else None
            if disc is not None:
                disc.save(covers / f"{stem}{suffix}.png", "PNG", optimize=True)
                result[kind] = f"{stem}{suffix}.png"
            else:
                image = squared(image)
                image.thumbnail((SAVE_SIDE, SAVE_SIDE))
                image.save(covers / f"{stem}{suffix}.jpg", "JPEG", quality=88)
                result[kind] = f"{stem}{suffix}.jpg"
            result[f"{kind}_source"] = source
        back_pick, disc_pick = answer["back_candidate"], answer["disc_candidate"]
        seen: set[int] = set()
        for pick in answer["page_candidates"]:
            if 1 <= pick <= len(candidates) and pick not in seen and pick not in (back_pick, disc_pick):
                seen.add(pick)
                picked_pages.append(candidates[pick - 1][2])
    # The archive's pages are filed as pages, and in order: where it has them, they are the
    # booklet. Otherwise the ones picked out of the unlabelled pictures. A lone page is no more
    # than the booklet picture already kept, and is not a booklet to turn through.
    pages = filed_pages if len(filed_pages) >= 2 else picked_pages
    if len(pages) >= 2:
        for number, data in enumerate(pages[:MAX_PAGES], start=1):
            image = Image.open(io.BytesIO(data)).convert("RGB")
            turn = upright_turn(client, args.model, args.effort, image, spent)
            if turn:
                image = image.rotate(-turn, expand=True)
            image.thumbnail((PAGE_SIDE, PAGE_SIDE))
            name = f"{stem}-p{number:02d}.jpg"
            image.save(covers / name, "JPEG", quality=82)
            result["pages"].append(name)
        result["pages_source"] = "archive" if pages is filed_pages else "discogs"
    return result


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
    parser.add_argument("--cut-out-discs", action="store_true", help="go over the disc pictures already saved and cut each disc out of its background, where it is one on a plain ground")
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
    if args.cut_out_discs:
        done: dict[str, str] = {}
        for answer in state.values():
            old = answer.get("disc", "")
            if not old.endswith(".jpg"):
                continue
            if old not in done:
                done[old] = old
                try:
                    disc = cut_out(Image.open(covers / old))
                except Exception:
                    disc = None
                if disc is not None:
                    new = old[:-4] + ".png"
                    disc.save(covers / new, "PNG", optimize=True)
                    (covers / old).unlink(missing_ok=True)
                    done[old] = new
            answer["disc"] = done[old]
        state_path.write_text(json.dumps(state, ensure_ascii=False, indent=1), encoding="utf-8")
        changed = sorted(new for old, new in done.items() if new != old)
        print(f"Discs: {len(changed)} cut out of their backgrounds, {len(done) - len(changed)} left as they are.")
        new_files_first = changed
    else:
        new_files_first = []

    recheck = norm(args.recheck)
    todo = [e for e in manifest["albums"] if state.get(state_key(e), {}).get("v") != VERSION or (recheck and any(recheck in norm(t) for t in e.get("titles", [])))]
    if args.only:
        only = re.compile(args.only, re.IGNORECASE)
        todo = [e for e in todo if only.search(" - ".join(album_names(e)))]
    if args.limit:
        todo = todo[: args.limit]
    print(f"{len(manifest['albums'])} albums listed, {len(todo)} to look at.")

    spent = {"input": 0, "output": 0}
    new_files: list[str] = list(new_files_first)
    # The same album filed more than once - a second copy, another disc of a set - is looked up
    # once, and every copy of it given the one answer.
    def same_album(entry: dict) -> str:
        artist, title = album_names(entry)
        return norm(artist) + "|" + norm(title)

    answered: dict[str, dict] = {}
    for entry in manifest["albums"]:
        answer = state.get(state_key(entry))
        if answer and answer.get("v") == VERSION:
            answered.setdefault(same_album(entry), answer)

    def publish() -> None:
        """Write what is known so far into the list and send it, with any covers not yet sent."""
        for entry in manifest["albums"]:
            answer = state.get(state_key(entry))
            for kind in ("back", "disc", "booklet", "pages"):
                if answer is not None and (kind == "back" or answer.get(kind)):
                    entry[kind] = answer.get(kind, "")
                else:
                    entry.pop(kind, None)
        manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
        if args.no_push:
            return
        everything = sorted({name for a in state.values() for name in [a.get("back"), a.get("disc"), a.get("booklet"), *a.get("pages", [])] if name and (covers / name).is_file()})
        try:
            push(args, manifest_path, covers, everything if args.push_all else list(new_files))
            new_files.clear()
            args.push_all = False
        except (subprocess.CalledProcessError, OSError) as e:
            print(f"Could not send to the Shield ({e}); will try again later in the run.")

    for number, entry in enumerate(todo, start=1):
        artist, title = album_names(entry)
        if same_album(entry) in answered:
            state[state_key(entry)] = answered[same_album(entry)]
            state_path.write_text(json.dumps(state, ensure_ascii=False, indent=1), encoding="utf-8")
            print(f"[{number}/{len(todo)}] {artist} - {title}: as the other copy of it")
            continue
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
        answered[same_album(entry)] = result
        new_files.extend(result[kind] for kind in ("back", "disc", "booklet") if result[kind])
        new_files.extend(result["pages"])
        got = ", ".join(f"{kind} ({result[kind + '_source']}" + (f", turned {result[kind + '_turned']}°" if result.get(kind + "_turned") else "") + ")" for kind in ("back", "disc", "booklet") if result[kind])
        if result["pages"]:
            got = ", ".join(filter(None, [got, f"{len(result['pages'])} pages ({result['pages_source']})"]))
        print(f"[{number}/{len(todo)}] {artist} - {title}: {got or 'nothing'} - {result.get('why', '')}")
        state_path.write_text(json.dumps(state, ensure_ascii=False, indent=1), encoding="utf-8")
        if number % 100 == 0:
            publish()

    publish()
    done = [a for a in state.values() if a.get("v") == VERSION]
    counts = ", ".join(f"{sum(1 for a in done if a.get(kind))} {kind}s" for kind in ("back", "disc", "booklet"))
    counts += f", {sum(1 for a in done if a.get('pages'))} booklets to turn through"
    print(f"So far: {len(done)} of {len(manifest['albums'])} albums looked at; {counts}.")
    print(f"Tokens this run: {spent['input']:,} in, {spent['output']:,} out.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
