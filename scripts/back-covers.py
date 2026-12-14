"""Finds checked pictures of each album in the music folder - its back cover, its disc (a whole
CD or record), its record label close up, and something from inside the case - and hands them to
Roon Shield.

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

What is kept is gone over before it is listed: a page with nothing on it (the blank side of an
insert, a plain inner sleeve) is left out, and so is a second copy of a picture the album already
has. And every run ends by making the Shield's folder of pictures match the list - sending what
it lacks or has an old version of, removing what the list no longer names - so a run that could
not reach the Shield is made good by the next one that can.

    python scripts/back-covers.py --limit 12          # try it on a dozen albums
    python scripts/back-covers.py                     # everything not yet looked at
    python scripts/back-covers.py --no-push           # don't send to the Shield
    python scripts/back-covers.py --recheck "Funeral" # look again at albums matching a title
    python scripts/back-covers.py --redo-discs        # pick the disc and label again for records
    python scripts/back-covers.py --limit 0 --sync    # look at nothing; just tidy and send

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
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageStat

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
TIDY_VERSION = 1          # of how blank and duplicate pictures are weeded; answers carry it as "tidy"
# A picture with nothing on it: next to no spread in its brightness, and next to no edges. (A
# page of small print on a plain ground has little spread too, but its print is all edges; and a
# page of faint print is still a page - the bounds are tight enough to keep it.)
BLANK_SPREAD, BLANK_EDGES = 3.5, 5.0
# Two pictures are the same one when what differs between them is under a tenth of the detail in
# them. Pages of print on the same ground are alike in everything but the print, and score 0.3
# and up; the two sides of an inner sleeve or the two labels of a record, 0.12 and up.
SAME_PICTURE = 0.10

SYSTEM = """You are sorting pictures of a record release.

You are given the album's artist and title, its front cover for reference (when there is one), and \
numbered candidate pictures taken from public discography sites. Most are unlabelled; a few carry \
a note of what the person who filed them called them, which is usually right. Among them there may \
be the back of the sleeve or case, the disc itself, record labels, inner sleeves, booklet pages, \
obi strips, spines, stickers, a second copy of the front cover, or a photo of the whole package. \
Any of them may be lying on its side or upside down; that does not count against it.

Answer four things, each with a candidate's number, or 0 if no candidate fits. Prefer answering 0 \
to guessing, and do not give the same candidate twice.

back_candidate: the outside back of the sleeve, jewel-case inlay or digipak for this album - what \
you would see if you turned the record over. It usually carries a track listing, credits, a barcode \
or label logos, but some are plain artwork. Not a disc, a label, an inner sleeve, a booklet page, a \
gatefold spread, or another front cover. If two candidates are both the back, pick the cleaner, \
squarer, better lit one.

disc_candidate: the whole disc, seen flat on from its printed side and filling most of the \
picture: a CD's printed face, or a whole vinyl record - its outer edge and grooves in view all the \
way round, with the label in the middle. Not a close-up of a record's label with little or none of \
the vinyl round it: that is label_candidate. One disc only (the first, if there are several), and \
not a disc sitting in its tray or sleeve with other things in view.

label_candidate: a close-up of a vinyl record's label - the printed paper centre, filling most of \
the picture - side A (or 1) if there is a choice. 0 for a CD, and 0 if the only picture with the \
label in it is the whole record given as disc_candidate.

booklet_candidate: something from inside the package to stand for the booklet - its cover or a \
page, an inner sleeve, an insert, the inside of a gatefold or digipak panel. One page or panel, \
about square. Not the front cover again, and not the back cover.

page_candidates: every candidate that is a page of the booklet or other printed matter from \
inside the package - booklet pages and two-page spreads, lyric sheets, inserts, inner sleeves, \
the inside of a gatefold - in the order you would turn through them, starting with the booklet's \
cover if it is there. Not discs, labels, the outside back, spines, stickers or the front cover. \
Leave out a page with nothing printed on it, and a second \
copy of a page already listed. An empty list if there are none."""

ANSWER_SCHEMA = {
    "type": "object",
    "properties": {
        "back_candidate": {"type": "integer", "description": "Number of the candidate that is the back cover, or 0."},
        "disc_candidate": {"type": "integer", "description": "Number of the candidate that is the whole disc, or 0."},
        "label_candidate": {"type": "integer", "description": "Number of the candidate that is a close-up of the record's label, or 0."},
        "booklet_candidate": {"type": "integer", "description": "Number of the candidate from inside the package, or 0."},
        "page_candidates": {"type": "array", "items": {"type": "integer"}, "description": "Numbers of the candidates that are booklet pages or inserts, in reading order."},
        "reason": {"type": "string", "description": "One short sentence."},
    },
    "required": ["back_candidate", "disc_candidate", "label_candidate", "booklet_candidate", "page_candidates", "reason"],
    "additionalProperties": False,
}

# The same two questions alone, for going over albums already answered (--redo-discs).
DISCS_SYSTEM = SYSTEM.split("\n\nAnswer four things")[0] + """

Answer two things, each with a candidate's number, or 0 if no candidate fits. Prefer answering 0 \
to guessing, and do not give the same candidate twice.

""" + SYSTEM.split("\n\ndisc_candidate: ")[1].split("\n\nbooklet_candidate:")[0].join(["disc_candidate: ", ""])
DISCS_SCHEMA = {
    "type": "object",
    "properties": {k: ANSWER_SCHEMA["properties"][k] for k in ("disc_candidate", "label_candidate", "reason")},
    "required": ["disc_candidate", "label_candidate", "reason"],
    "additionalProperties": False,
}
DISCS_VERSION = 2         # of how the disc and label are picked; answers carry it as "discs_v"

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
    None if the picture is not a disc on a plain light ground (a photograph of one on a table, a
    record on black), which is left as it is.

    Most scans are a disc on the white of the scanner's lid. The ground is read off the corners;
    whatever differs from it is the disc, and that has to come out round. A dark ground is not
    taken away: black vinyl does not differ from it, and only the label would be left."""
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
    if sum(ground) / 3 < 150:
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


class Sight:
    """What is needed of a saved picture to tell whether it is blank, or another over again."""

    def __init__(self, path: Path):
        image = Image.open(path)
        if image.mode == "RGBA":  # a cut-out disc: judged as it is shown, on the dark
            ground = Image.new("RGB", image.size, (0, 0, 0))
            ground.paste(image, mask=image.split()[3])
            image = ground
        grey = image.convert("L")
        self.shape = grey.width / grey.height
        small = grey.copy()
        small.thumbnail((256, 256))
        edges = small.filter(ImageFilter.FIND_EDGES).crop((2, 2, small.width - 2, small.height - 2))
        self.blank = ImageStat.Stat(small).stddev[0] < BLANK_SPREAD and ImageStat.Stat(edges).mean[0] < BLANK_EDGES
        self.coarse = grey.resize((64, 64), Image.BOX)
        # Its detail alone - what is left between a slight blur and a heavy one - so that neither
        # the scan's exposure nor its sharpness comes into the comparison.
        even = grey.resize((256, 256), Image.LANCZOS)
        self.detail = ImageChops.subtract(even.filter(ImageFilter.GaussianBlur(2)), even.filter(ImageFilter.GaussianBlur(16)), 1, 128)
        self.amount = ImageStat.Stat(ImageChops.difference(self.detail, Image.new("L", self.detail.size, 128))).mean[0]

    def same_as(self, other: "Sight") -> bool:
        if abs(self.shape - other.shape) > 0.08 * max(self.shape, other.shape):
            return False
        if ImageStat.Stat(ImageChops.difference(self.coarse, other.coarse)).mean[0] >= 14:
            return False
        apart = ImageStat.Stat(ImageChops.difference(self.detail, other.detail)).mean[0]
        return apart / (self.amount + other.amount + 0.05) < SAME_PICTURE


def tidy(answer: dict, covers: Path, sights: dict[str, Sight | None]) -> None:
    """Weed an album's answer, in place: booklet pages that are blank, that are not on file, or
    that are a picture the album already has (its back, its disc, its label, an earlier page) go
    from the list; and the one picture from inside the case goes likewise."""
    def sight(name: str) -> Sight | None:
        if name not in sights:
            try:
                sights[name] = Sight(covers / name)
            except Exception:
                sights[name] = None
        return sights[name]

    others = [s for s in (sight(answer[kind]) for kind in ("back", "disc", "label") if answer.get(kind)) if s]
    kept: list[str] = []
    for name in answer.get("pages", []):
        seen = sight(name)
        if seen is None or seen.blank or any(seen.same_as(o) for o in others) or any(seen.same_as(sights[k]) for k in kept):
            continue
        kept.append(name)
    answer["pages"] = kept
    if answer.get("booklet"):
        seen = sight(answer["booklet"])
        if seen is None or seen.blank or any(seen.same_as(o) for o in others):
            answer["booklet"] = ""
    answer["tidy"] = TIDY_VERSION


def pictures_of(answer: dict) -> set[str]:
    """The files an answer names."""
    return {name for name in [answer.get("back"), answer.get("disc"), answer.get("label"), answer.get("booklet"), *answer.get("pages", [])] if name}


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


def gather(entry: dict, hosts: dict[str, Paced]) -> tuple[list[tuple[str, str, bytes]], list[bytes], bytes | None]:
    """The pictures to choose among for an album: (source, what it was filed as, picture) for each
    candidate; the archive's booklet pages, in order; and its front cover, for reference."""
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
    front = hosts["images"].get(front_url) if front_url else None
    return candidates, filed_pages, front


def save_record(candidates: list[tuple[str, str, bytes]], answer: dict, stem: str, covers: Path, result: dict, taken: set[int]) -> None:
    """The disc and label pictures [answer] picks, saved under [covers] and named in [result]:
    the whole disc cut out of a plain light ground where it is on one, and the label as
    photographed, for reading. Never one made up from the other."""
    for kind in ("disc", "label"):
        pick = answer.get(f"{kind}_candidate", 0)
        if not 1 <= pick <= len(candidates) or pick in taken or not squarish(candidates[pick - 1][2]):
            continue
        taken.add(pick)
        source, _, data = candidates[pick - 1]
        image = Image.open(io.BytesIO(data)).convert("RGB")
        disc = cut_out(image) if kind == "disc" else None
        if disc is not None:
            disc.save(covers / f"{stem}-disc.png", "PNG", optimize=True)
            result[kind] = f"{stem}-disc.png"
        else:
            image = squared(image)
            image.thumbnail((PAGE_SIDE, PAGE_SIDE) if kind == "label" else (SAVE_SIDE, SAVE_SIDE))
            image.save(covers / f"{stem}-{kind}.jpg", "JPEG", quality=88)
            result[kind] = f"{stem}-{kind}.jpg"
        result[f"{kind}_source"] = source
    result["discs_v"] = DISCS_VERSION


def look_up(entry: dict, client: anthropic.Anthropic, args, hosts: dict[str, Paced], covers: Path, spent: dict) -> dict:
    """One album's answer for the state file: the file names of its back cover, disc, label and
    booklet pictures ("" for each not found) and of its booklet's pages, and how they were
    reached."""
    artist, title = album_names(entry)
    candidates, filed_pages, front = gather(entry, hosts)
    result = {"v": VERSION, "back": "", "disc": "", "label": "", "booklet": "", "pages": [], "candidates": len(candidates)}
    if not candidates and not filed_pages:
        return {**result, "why": "no pictures found"}
    stem = hashlib.sha1(state_key(entry).encode("utf-8")).hexdigest()[:16]
    picked_pages: list[bytes] = []
    if candidates:
        answer = ask(client, args.model, args.effort, artist, title, front, [(filed, data) for _, filed, data in candidates], spent)
        result["why"] = answer["reason"]
        taken: set[int] = set()
        # The disc first, so that a whole record is the disc and not taken for anything else.
        save_record(candidates, answer, stem, covers, result, taken)
        for kind, suffix in (("back", ""), ("booklet", "-booklet")):
            pick = answer[f"{kind}_candidate"]
            # One face of the sleeve or case is square, whatever the model made of a spread.
            if not 1 <= pick <= len(candidates) or pick in taken or not squarish(candidates[pick - 1][2]):
                continue
            taken.add(pick)
            source, _, data = candidates[pick - 1]
            image = Image.open(io.BytesIO(data)).convert("RGB")
            turn = upright_turn(client, args.model, args.effort, image, spent)
            if turn:
                image = image.rotate(-turn, expand=True)  # PIL turns anticlockwise
                result[f"{kind}_turned"] = turn
            image = squared(image)
            image.thumbnail((SAVE_SIDE, SAVE_SIDE))
            image.save(covers / f"{stem}{suffix}.jpg", "JPEG", quality=88)
            result[kind] = f"{stem}{suffix}.jpg"
            result[f"{kind}_source"] = source
        not_pages = (answer["back_candidate"], answer["disc_candidate"], answer["label_candidate"])
        seen: set[int] = set()
        for pick in answer["page_candidates"]:
            if 1 <= pick <= len(candidates) and pick not in seen and pick not in not_pages:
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


def redo_discs(entry: dict, answer: dict, client: anthropic.Anthropic, args, hosts: dict[str, Paced], covers: Path, spent: dict) -> None:
    """Pick an answered album's disc and label again, in place in [answer]; everything else in it
    is left as it was. The old disc picture is removed if it is no longer the disc."""
    artist, title = album_names(entry)
    candidates, _, front = gather(entry, hosts)
    # Only what could be a disc or a label: a back, a booklet scan or a page is not worth showing.
    candidates = [c for c in candidates if c[1] in ("", "disc") and squarish(c[2])]
    old = answer.get("disc", "")
    for key in ("disc", "label", "disc_source", "label_source"):
        answer.pop(key, None)
    answer["disc"], answer["label"] = "", ""
    if candidates:
        content: list[dict] = [{"type": "text", "text": f"Album: {title}\nArtist: {artist or 'Various Artists'}"}]
        front_view = as_view(front) if front else None
        if front_view:
            content += [{"type": "text", "text": "Front cover, for reference:"}, front_view]
        for number, (_, filed, data) in enumerate(candidates, start=1):
            note = f" (filed as: {filed})" if filed else ""
            content += [{"type": "text", "text": f"Candidate {number}{note}:"}, as_view(data)]
        content.append({"type": "text", "text": "Which candidate is the whole disc, and which a close-up of the record's label?"})
        picked = answer_to(client, args.model, args.effort, DISCS_SYSTEM, content, DISCS_SCHEMA, spent)
        answer["discs_why"] = picked["reason"]
        stem = hashlib.sha1(state_key(entry).encode("utf-8")).hexdigest()[:16]
        save_record(candidates, picked, stem, covers, answer, set())
    answer["discs_v"] = DISCS_VERSION
    if old and old != answer["disc"]:
        (covers / old).unlink(missing_ok=True)


# Albums whose disc, as first picked, may be a record's label: their answer speaks of vinyl.
VINYL_WORDS = re.compile(r"vinyl|label|record|\blp\b|side (a|1|one)\b|33|45 ?rpm", re.IGNORECASE)


# ---- the run -----------------------------------------------------------------------------------

def properties(path: Path) -> dict[str, str]:
    if not path.is_file():
        return {}
    pairs = (line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines() if "=" in line and not line.lstrip().startswith("#"))
    return {key.strip(): value.strip() for key, value in pairs}


PICTURE_NAME = re.compile(r"^[0-9a-f]{16}(-[a-z0-9]+)?\.(jpg|png)$")


def sync(args, manifest: Path, covers: Path, names: set[str]) -> None:
    """Make the Shield's folder of pictures hold [names] and nothing else, then send the list.
    What it has is asked of it each time rather than remembered, so whatever an earlier run
    failed to send is sent by this one."""
    if Path(args.adb_key).is_file() and not os.environ.get("ADB_VENDOR_KEYS"):
        os.environ["ADB_VENDOR_KEYS"] = args.adb_key
    device = f"{args.shield_ip}:5555"

    def adb(*command: str) -> str:
        return subprocess.run([args.adb, "-s", device, *command], check=True, capture_output=True).stdout.decode("utf-8", "replace")

    subprocess.run([args.adb, "connect", device], check=True, capture_output=True)
    adb("shell", f"mkdir -p {REMOTE_DIR}/backcovers")
    there: dict[str, int] = {}
    for line in adb("shell", f"ls -l {REMOTE_DIR}/backcovers").splitlines():
        parts = line.split()
        if len(parts) >= 8 and parts[4].isdigit() and PICTURE_NAME.match(parts[-1]):
            there[parts[-1]] = int(parts[4])
    send = sorted(name for name in names if (covers / name).is_file() and there.get(name) != (covers / name).stat().st_size)
    for at in range(0, len(send), 40):
        adb("push", *(str(covers / name) for name in send[at: at + 40]), f"{REMOTE_DIR}/backcovers/")
    # The list next, and by renaming, so the app never reads half of it or a name it hasn't got.
    adb("push", str(manifest), f"{REMOTE_DIR}/local-albums.json.tmp")
    adb("shell", f"mv {REMOTE_DIR}/local-albums.json.tmp {REMOTE_DIR}/local-albums.json")
    # And last what the list no longer names. Never the lot: a list naming nothing is a list
    # gone wrong, not a Shield to be emptied.
    gone = sorted(set(there) - names) if names else []
    for at in range(0, len(gone), 200):
        adb("shell", "rm -f " + " ".join(f"{REMOTE_DIR}/backcovers/{name}" for name in gone[at: at + 200]))
    print(f"Shield {device}: sent {len(send)} pictures and the list, removed {len(gone)}; it has {len(names)}.")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--manifest", default=r"C:\Services\roon-shield\local-albums.json")
    parser.add_argument("--properties", default=str(Path(__file__).resolve().parent.parent / "local.properties"))
    parser.add_argument("--model", default="claude-opus-5-5")
    parser.add_argument("--effort", default="low", choices=["low", "medium", "high", "xhigh", "max"])
    parser.add_argument("--limit", type=int, default=0, help="look at no more than this many albums this run")
    parser.add_argument("--only", default="", help='look only at albums whose "artist - title" matches this regular expression')
    parser.add_argument("--recheck", default="", help="look again at albums whose title contains this")
    parser.add_argument("--redo-discs", action="store_true", help="pick the disc and the label again for albums already answered whose disc may be a record's label, and nothing else")
    parser.add_argument("--cut-out-discs", action="store_true", help="go over the disc pictures already saved and cut each disc out of its background, where it is one on a plain ground")
    parser.add_argument("--no-push", action="store_true")
    parser.add_argument("--sync", action="store_true", help="look at no albums: only tidy what is kept and bring the Shield into line with it")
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

    recheck = norm(args.recheck)
    todo = [e for e in manifest["albums"] if state.get(state_key(e), {}).get("v") != VERSION or (recheck and any(recheck in norm(t) for t in e.get("titles", [])))]
    if args.redo_discs:
        # Albums answered before the disc and the label were told apart, whose disc may be a
        # record's label; each album once, however many copies of it are filed.
        redo, seen_albums = [], set()
        for e in manifest["albums"]:
            a = state.get(state_key(e))
            key = norm(album_names(e)[0]) + "|" + norm(album_names(e)[1])
            if a and a.get("v") == VERSION and a.get("disc") and a.get("discs_v") != DISCS_VERSION and key not in seen_albums and VINYL_WORDS.search(a.get("why", "")):
                seen_albums.add(key)
                redo.append(e)
        todo = redo
    if args.only:
        only = re.compile(args.only, re.IGNORECASE)
        todo = [e for e in todo if only.search(" - ".join(album_names(e)))]
    if args.limit:
        todo = todo[: args.limit]
    if args.sync:
        todo = []
    print(f"{len(manifest['albums'])} albums listed, {len(todo)} to look at.")

    spent = {"input": 0, "output": 0}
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

    sights: dict[str, Sight | None] = {}

    def weed() -> None:
        """Tidy every answer not yet tidied, and delete the pictures no answer names any more."""
        untidy = [a for a in state.values() if a.get("v") == VERSION and a.get("tidy") != TIDY_VERSION]
        if not untidy:
            return
        before = set().union(*(pictures_of(a) for a in state.values()))
        for answer in untidy:
            tidy(answer, covers, sights)
        dropped = before - set().union(*(pictures_of(a) for a in state.values()))
        state_path.write_text(json.dumps(state, ensure_ascii=False, indent=1), encoding="utf-8")
        for name in dropped:
            (covers / name).unlink(missing_ok=True)
        if dropped:
            print(f"Weeded {len(dropped)} blank or duplicate pictures from {len(untidy)} albums.")

    def publish() -> None:
        """Write what is known so far into the list and bring the Shield into line with it."""
        weed()
        for entry in manifest["albums"]:
            answer = state.get(state_key(entry))
            for kind in ("back", "disc", "label", "booklet", "pages"):
                if answer is not None and (kind == "back" or answer.get(kind)):
                    entry[kind] = answer.get(kind, "")
                else:
                    entry.pop(kind, None)
        manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
        if args.no_push:
            return
        listed = set().union(*(pictures_of(entry) for entry in manifest["albums"]))
        try:
            sync(args, manifest_path, covers, listed)
        except (subprocess.CalledProcessError, OSError) as e:
            print(f"Could not send to the Shield ({e}); the next run that reaches it will.")

    if args.redo_discs:
        for number, entry in enumerate(todo, start=1):
            artist, title = album_names(entry)
            answer = state[state_key(entry)]
            try:
                redo_discs(entry, answer, client, args, hosts, covers, spent)
            except Refused as e:
                print(f"[{number}/{len(todo)}] {artist} - {title}: declined ({e}); left as it was")
                continue
            except anthropic.AuthenticationError:
                print("Anthropic credentials were not accepted. Stopping.")
                return 2
            except anthropic.RateLimitError:
                print("Rate limited by the Claude API. Stopping; run again later to carry on.")
                break
            except (anthropic.APIStatusError, anthropic.APIConnectionError, urllib.error.URLError, OSError, RuntimeError, ValueError) as e:
                print(f"[{number}/{len(todo)}] {artist} - {title}: failed ({e}); left as it was")
                continue
            # Every copy of the album filed gets the same disc and label.
            for other in manifest["albums"]:
                a = state.get(state_key(other))
                if a is not None and a is not answer and same_album(other) == same_album(entry):
                    for key in ("disc", "label", "disc_source", "label_source", "discs_v", "discs_why"):
                        a.pop(key, None)
                        if key in answer:
                            a[key] = answer[key]
            answer.pop("tidy", None)  # a new disc or label: its pages are checked against it again
            got = ", ".join(f"{kind} ({answer[kind + '_source']})" for kind in ("disc", "label") if answer.get(kind)) or "neither"
            print(f"[{number}/{len(todo)}] {artist} - {title}: {got} - {answer.get('discs_why', '')}")
            state_path.write_text(json.dumps(state, ensure_ascii=False, indent=1), encoding="utf-8")
            if number % 100 == 0:
                publish()
        todo = []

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
        got = ", ".join(f"{kind} ({result[kind + '_source']}" + (f", turned {result[kind + '_turned']}°" if result.get(kind + "_turned") else "") + ")" for kind in ("back", "disc", "label", "booklet") if result[kind])
        if result["pages"]:
            got = ", ".join(filter(None, [got, f"{len(result['pages'])} pages ({result['pages_source']})"]))
        print(f"[{number}/{len(todo)}] {artist} - {title}: {got or 'nothing'} - {result.get('why', '')}")
        state_path.write_text(json.dumps(state, ensure_ascii=False, indent=1), encoding="utf-8")
        if number % 100 == 0:
            publish()

    publish()
    done = [a for a in state.values() if a.get("v") == VERSION]
    counts = ", ".join(f"{sum(1 for a in done if a.get(kind))} {kind}s" for kind in ("back", "disc", "label", "booklet"))
    counts += f", {sum(1 for a in done if a.get('pages'))} booklets to turn through"
    print(f"So far: {len(done)} of {len(manifest['albums'])} albums looked at; {counts}.")
    print(f"Tokens this run: {spent['input']:,} in, {spent['output']:,} out.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
