#!/usr/bin/env python3
"""S26 Radar code hunter.

Looks for Samsung promo codes (like GALAXYAPRIL, NEWGALAXY10, B2S2026) posted
publicly on Dutch and Italian sites, and writes them to codes.json.

Ground rules, so nobody gets blocked or in trouble:
  * only public RSS feeds and public pages; never logs in, never touches a
    checkout, never tries a code
  * checks robots.txt for every host and skips what it disallows
  * says who it is in the User-Agent
  * one request per source per run, with a pause between requests
  * a host that answers 403/429/503 is left alone for 24 hours
  * remembers ETag / Last-Modified so unchanged feeds cost almost nothing

Standard library only. Run:  python3 scripts/code_hunter.py [--dry-run]
"""
from __future__ import annotations

import argparse
import email.utils
import html
import io
import json
import os
import random
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import urllib.robotparser
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CODES_FILE = ROOT / "codes.json"
STATE_FILE = ROOT / ".radar-state.json"
KNOWN_FILE = ROOT / "known-codes.json"   # codes added by hand (tested by you, or confirmed elsewhere)
REPO_URL = "https://github.com/Jigoku2010-code/s26-radar"
USER_AGENT = f"S26RadarBot/1.0 (+{REPO_URL}; personal deal alert, about 8 requests per site per day)"

MAX_ITEM_AGE_DAYS = 30      # ignore feed items older than this
KEEP_CODE_DAYS = 45         # drop a code this long after it was last seen
HOST_COOLDOWN_HOURS = 24    # after a 403/429/503
DELAY_RANGE = (5.0, 9.0)    # seconds between requests to the same host
TIMEOUT = 30
MAX_BYTES = 3_000_000
CRAWL_PAGES_PER_RUN = 12   # Samsung offer subpages + T&C PDFs per country per run (rotates through all of them)
DROP_EXPIRED_AFTER_DAYS = 7

GN = "https://news.google.com/rss/search?q={q}&hl={hl}&gl={gl}&ceid={gl}:{hl}"

def gnews(query: str, country: str) -> str:
    hl = {"NL": "nl", "IT": "it"}[country]
    return GN.format(q=urllib.parse.quote_plus(query), hl=hl, gl=country)

# country=None means "work it out from the text" (international sites).
SOURCES = [
    # Samsung itself
    {"id": "samsung-nl-newsroom", "name": "Samsung Newsroom NL", "country": "NL", "kind": "rss", "url": "https://news.samsung.com/nl/feed"},
    {"id": "samsung-it-newsroom", "name": "Samsung Newsroom Italia", "country": "IT", "kind": "rss", "url": "https://news.samsung.com/it/feed"},
    # The offer pages are crawled: every /offer/ subpage and every terms-and-conditions PDF they link to.
    {"id": "samsung-nl-offers", "name": "Samsung.com NL offers", "country": "NL", "kind": "html", "crawl": "/nl/offer/", "url": "https://www.samsung.com/nl/offer/"},
    {"id": "samsung-it-offers", "name": "Samsung.com IT offerte", "country": "IT", "kind": "html", "crawl": "/it/offer/", "url": "https://www.samsung.com/it/offer/"},
    # Dutch deal community and tech sites
    {"id": "pepper-nl-hot", "name": "Pepper NL (hot)", "country": "NL", "kind": "rss", "url": "https://nl.pepper.com/rss/hot"},
    {"id": "pepper-nl-all", "name": "Pepper NL (new)", "country": "NL", "kind": "rss", "url": "https://nl.pepper.com/rss/nieuw"},
    {"id": "androidplanet", "name": "Android Planet", "country": "NL", "kind": "rss", "url": "https://www.androidplanet.nl/feed/"},
    {"id": "androidworld", "name": "Androidworld", "country": "NL", "kind": "rss", "url": "https://androidworld.nl/feed/"},
    {"id": "galaxyclub", "name": "Galaxyclub", "country": "NL", "kind": "rss", "url": "https://www.galaxyclub.nl/feed/"},
    # Italian tech sites (they often get their own Samsung Shop codes)
    {"id": "tuttoandroid", "name": "TuttoAndroid", "country": "IT", "kind": "rss", "url": "https://www.tuttoandroid.net/feed/"},
    {"id": "smartworld", "name": "Smartworld", "country": "IT", "kind": "rss", "url": "https://www.smartworld.it/feed"},
    {"id": "tecnoandroid", "name": "TecnoAndroid", "country": "IT", "kind": "rss", "url": "https://www.tecnoandroid.it/feed/"},
    {"id": "tomshw", "name": "Tom's Hardware Italia", "country": "IT", "kind": "rss", "url": "https://www.tomshw.it/feed"},
    {"id": "hdblog", "name": "HDblog", "country": "IT", "kind": "rss", "url": "https://www.hdblog.it/feed/"},
    {"id": "xiaomitoday", "name": "XiaomiToday", "country": "IT", "kind": "rss", "url": "https://www.xiaomitoday.it/feed/"},
    {"id": "mondomobileweb", "name": "MondoMobileWeb", "country": "IT", "kind": "rss", "url": "https://www.mondomobileweb.it/feed/"},
    {"id": "smartphonology", "name": "Smartphonology", "country": "IT", "kind": "rss", "url": "https://www.smartphonology.it/feed/"},
]

# --------------------------------------------------------------------------
# Text helpers

BLOCK_TAGS = {"p", "div", "li", "br", "tr", "td", "h1", "h2", "h3", "h4", "h5", "h6",
              "section", "article", "blockquote", "ul", "ol", "table", "figure", "header", "footer"}


class TextExtractor(HTMLParser):
    """HTML to text, one line per block, script/style skipped."""

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.parts: list[str] = []
        self.skip = 0

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style", "noscript", "svg"):
            self.skip += 1
        elif tag in BLOCK_TAGS:
            self.parts.append("\n")

    def handle_endtag(self, tag):
        if tag in ("script", "style", "noscript", "svg"):
            self.skip = max(0, self.skip - 1)
        elif tag in BLOCK_TAGS:
            self.parts.append("\n")

    def handle_data(self, data):
        if not self.skip:
            self.parts.append(data)


def html_to_text(s: str) -> str:
    p = TextExtractor()
    try:
        p.feed(s)
        p.close()
    except Exception:
        return re.sub(r"<[^>]+>", " ", s)
    text = "".join(p.parts)
    text = re.sub(r"[ \t\r\f\v\u00a0]+", " ", text)
    return re.sub(r"\n\s*\n+", "\n", text).strip()


def paragraphs(text: str) -> list[str]:
    out = []
    for line in text.split("\n"):
        line = line.strip()
        if len(line) > 600:  # very long blocks: split into sentences-ish chunks
            out.extend(c.strip() for c in re.split(r"(?<=[.!?])\s+(?=[A-Z0-9])", line) if c.strip())
        elif line:
            out.append(line)
    return out


# --------------------------------------------------------------------------
# Code detection

KEYWORDS = (r"kortingscode|actiecode|promocode|promotiecode|couponcode|vouchercode|cadeaucode|giftcode|"
            r"codice\s+(?:sconto|promozionale|promo|coupon|voucher)|codice|coupon\s+code|coupon|voucher|"
            r"promo\s+code|gift\s+code|discount\s+code|code")
FILLER = (r"(?:(?:de|het|een|met|van|deze|nieuwe|exclusieve|speciale|onze|il|lo|la|un|uno|una|con|del|della|"
          r"nostro|nuovo|esclusivo|speciale|seguente|promozionale|sconto|the|a|our|new|exclusive|special|"
          r"inserendo|usa|use|apply|applying)\s+){0,3}")
CODE_RE = re.compile(
    r"(?i:\b(?:" + KEYWORDS + r"))\b[\s:\"'“”‘’«»(\[–-]*" + r"(?i:" + FILLER + r")" + r"[\s:\"'“”‘’«»(\[]*"
    r"(?P<code>[A-Z0-9][A-Z0-9_]{3,19})\b(?![-./%€$])"
)
# Codes hidden in page data, e.g. "couponCode":"XMAS26"
JSON_CODE_RE = re.compile(r"""["'](?:coupon|promo|voucher|discount)_?code["']\s*:\s*["'](?P<code>[A-Z0-9][A-Z0-9_]{3,19})["']""", re.I)

STOPWORDS = {
    "SAMSUNG", "GALAXY", "ULTRA", "PLUS", "EDGE", "FLIP", "FOLD", "WATCH", "BUDS", "TAB", "BOOK", "PRO",
    "IVA", "BTW", "EUR", "EURO", "EUROS", "GRATIS", "FREE", "SALE", "SCONTO", "KORTING", "OFFERTA",
    "HTTP", "HTTPS", "HTML", "NULL", "TRUE", "FALSE", "NONE", "QR", "QRCODE", "PIN", "PUK", "IMEI",
    "OLED", "AMOLED", "LTE", "NFC", "USB", "WIFI", "ONE", "UI", "ANDROID", "APPLE", "IPHONE",
    "AMAZON", "COOLBLUE", "MEDIAMARKT", "UNIEURO", "BOL", "PAY", "SAMSUNGPAY", "OFF", "CODE", "CODICE",
    "COUPON", "VOUCHER", "PROMO", "ADV", "LEES", "VEDI", "QUI", "HIER", "KLIK", "SPECIALE",
}
NOT_CODE_RE = re.compile(r"^(?:\d+|\d+(?:GB|TB|MP|MAH|HZ|W|GHZ)|S\d{2}[A-Z]?|SM[A-Z0-9]*|[A-Z]\d{1,2}|\d{4}[A-Z]?|EAN\d*|20\d\d)$")

PERSONAL_RE = re.compile(r"(?i)(persoonlijke\s+(?:korting(?:s)?code|code|korting)|codice\s+(?:sconto\s+)?personal(?:e|izzato)|"
                         r"personal\s+(?:discount\s+)?code|kortingscode\s+(?:vrij)?spel|nieuwsbrief.{0,40}korting|newsletter.{0,40}sconto)")
SAMSUNG_RE = re.compile(r"(?i)\b(samsung|galaxy)\b")
S26U_RE = re.compile(r"(?i)\bS\s?26\s*ultra\b")
OTHER_BRAND_RE = re.compile(r"(?i)\b(honor|xiaomi|redmi|poco|oneplus|apple|iphone|pixel|google\s+pixel|motorola|oppo|realme|vivo|huawei|nothing\s+phone|sony|nokia|tcl)\b")
SWISS_RE = re.compile(r"(?i)\b(CHF|Schweiz|Svizzera|Suisse|Zwitserland|Switzerland|Zürich|Zurigo|Polarzauber)\b|samsung\.com/ch\b")
NL_RE = re.compile(r"(?i)\b(netherlands|nederland|dutch|samsung\.com/nl)\b")
IT_RE = re.compile(r"(?i)\b(italy|italia|italian|samsung\.com/it)\b")
PRICE_RE = re.compile(r"(?:€\s?(\d{1,2}[.\s]?\d{3}|\d{3})(?:[.,]\d{2})?|(\d{1,2}[.\s]?\d{3}|\d{3})(?:[.,]\d{2})?\s?(?:€|euro\b))", re.I)


def looks_like_code(tok: str) -> bool:
    if tok in STOPWORDS or NOT_CODE_RE.match(tok):
        return False
    if not re.search(r"[A-Z]", tok):
        return False
    letters = sum(c.isalpha() for c in tok)
    return letters >= 2


def prices_in(text: str) -> list[int]:
    out = []
    for m in PRICE_RE.finditer(text):
        raw = (m.group(1) or m.group(2) or "").replace(".", "").replace(" ", "")
        if raw.isdigit():
            v = int(raw)
            if 150 <= v <= 3000:
                out.append(v)
    return out


def snippet(par: str, code: str, width: int = 200) -> str:
    i = par.find(code)
    if i < 0 or len(par) <= width:
        return par[:width]
    start = max(0, i - width // 2)
    s = par[start:start + width]
    return ("…" if start else "") + s + ("…" if start + width < len(par) else "")


MONTHS = {
    "gennaio": 1, "febbraio": 2, "marzo": 3, "aprile": 4, "maggio": 5, "giugno": 6, "luglio": 7, "agosto": 8,
    "settembre": 9, "ottobre": 10, "novembre": 11, "dicembre": 12,
    "januari": 1, "februari": 2, "maart": 3, "april": 4, "mei": 5, "juni": 6, "juli": 7, "augustus": 8,
    "oktober": 10, "december": 12,
    "january": 1, "february": 2, "march": 3, "may": 5, "june": 6, "july": 7, "august": 8, "september": 9,
    "october": 10, "november": 11,
    "jan": 1, "feb": 2, "mar": 3, "apr": 4, "jun": 6, "jul": 7, "aug": 8, "sep": 9, "sept": 9, "oct": 10,
    "okt": 10, "nov": 11, "dec": 12, "dic": 12, "gen": 1, "giu": 6, "lug": 7, "ago": 8, "set": 9, "ott": 10,
}
_MON = "|".join(sorted(MONTHS, key=len, reverse=True))
DATE_RES = [
    (re.compile(r"\b(\d{1,2})[/.-](\d{1,2})[/.-](\d{4}|\d{2})\b"), "dmy"),
    (re.compile(r"(?i)\b(\d{1,2})(?:°|º)?\s+(" + _MON + r")\.?(?:\s+(\d{4}))?\b"), "d_mon_y"),
    (re.compile(r"(?i)\b(" + _MON + r")\.?\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?\b"), "mon_d_y"),
]
END_WORDS = re.compile(r"(?i)(fino\s+a(?:l|lle|llo)?|entro|non\s+oltre|scad\w*|\bal|\balle|t/m|t\.e\.m\.?|tot\s+en\s+met|"
                       r"geldig\s+(?:tot|t/m)|loopt\s+(?:af\s+op|tot)|verloopt|until|through|thru|expires?|ends?|valid\s+till|tot)"
                       r"(?:\W+(?:ore\s+)?\d{1,2}[:.]\d{2}(?::\d{2})?)?(?:\W+(?:del|dell|di|il|op|on|the))?\W*$")
BENEFITS_RE = re.compile(r"(?i)partners?[\s-]*reward|partner\s*(?:portal|programma|shop|store)|enhanced\s+partner|corporate|"
                         r"personeel|medewerker|dipendent|convenzion|rentepunten|ING[\s-]*(?:portaal|punten|winkel)|multistore|\bEPP\b")
STUDENT_RE = re.compile(r"(?i)samsung\s+student|education\s+(?:store|offer)|studenti|studentenkorting|unidays|universitybox")
PCT_RE = re.compile(r"(\d{1,2})\s?%")
EUR_RE = re.compile(r"(?:€\s?(\d{2,4})(?![.,]?\d)|(\d{2,4})\s?(?:€|euro)\b)", re.I)


def find_expiry(text: str, today: datetime | None = None) -> str | None:
    """Latest end date in text that follows words like 'fino al', 't/m', 'until'. ISO date or None."""
    today = today or now()
    best = None
    for rx, kind in DATE_RES:
        for m in rx.finditer(text):
            if not END_WORDS.search(text[max(0, m.start() - 45):m.start()]):
                continue
            try:
                if kind == "dmy":
                    d, mo, y = int(m.group(1)), int(m.group(2)), int(m.group(3))
                    y = y + 2000 if y < 100 else y
                elif kind == "d_mon_y":
                    d, mo, y = int(m.group(1)), MONTHS[m.group(2).lower()], int(m.group(3) or today.year)
                else:
                    mo, d, y = MONTHS[m.group(1).lower()], int(m.group(2)), int(m.group(3) or today.year)
                iso = datetime(y, mo, d).date().isoformat()
            except (ValueError, KeyError):
                continue
            best = max(best, iso) if best else iso
    return best


def find_discount(par: str, code: str) -> str | None:
    """The percentage or euro amount closest to the code in the paragraph."""
    i = max(par.find(code), 0)
    cands = [(abs(m.start() - i), m.group(1) + "%") for m in PCT_RE.finditer(par) if 0 < int(m.group(1)) <= 60]
    cands += [(abs(m.start() - i) + 5, "€" + (m.group(1) or m.group(2))) for m in EUR_RE.finditer(par)
              if 10 <= int(m.group(1) or m.group(2)) <= 600]
    return min(cands)[1] if cands else None


def code_type(text: str) -> str:
    if STUDENT_RE.search(text):
        return "student"
    if BENEFITS_RE.search(text):
        return "benefits"
    return "checkout"


def find_codes(title: str, text: str, today: datetime | None = None) -> list[dict]:
    """Return [{code, context, s26, prices, type, discount, expires}] for Samsung-looking codes in one article."""
    title_samsung = bool(SAMSUNG_RE.search(title))
    found: dict[str, dict] = {}
    pars = [title] + paragraphs(text)
    for idx, par in enumerate(pars):
        if SWISS_RE.search(par):
            continue
        for m in CODE_RE.finditer(par):
            code = m.group("code")
            if not looks_like_code(code):
                continue
            about_samsung = bool(SAMSUNG_RE.search(par)) or bool(re.search(r"(?i)\bS\s?26\b", par))
            if OTHER_BRAND_RE.search(par) and not about_samsung:
                continue  # e.g. an Honor ad in the middle of a Samsung article
            if not (about_samsung or title_samsung):
                continue
            hit = found.setdefault(code, {"code": code, "context": snippet(par, code), "s26": False, "prices": [],
                                          "type": None, "discount": None, "expires": None})
            hit["s26"] = hit["s26"] or bool(S26U_RE.search(par) or S26U_RE.search(title))
            hit["prices"] = sorted(set(hit["prices"] + prices_in(par)))[:6]
            near = " \n".join(pars[max(0, idx - 1):idx + 4])   # terms often sit in the next lines
            hit["type"] = hit["type"] if hit["type"] not in (None, "checkout") else code_type(par + " " + title)
            hit["discount"] = hit["discount"] or find_discount(par, code)
            hit["expires"] = hit["expires"] or find_expiry(par, today) or find_expiry(near, today)
    return list(found.values())


def find_json_codes(raw_html: str) -> list[dict]:
    out = {}
    for m in JSON_CODE_RE.finditer(raw_html):
        code = m.group("code").upper()
        if looks_like_code(code):
            out[code] = {"code": code, "context": "Found in the page's offer data", "s26": False, "prices": [],
                         "type": "checkout", "discount": None, "expires": None}
    return list(out.values())


# --------------------------------------------------------------------------
# Feeds

def _text(el, *names) -> str:
    for n in names:
        found = el.find(n)
        if found is not None:
            if found.text:
                return found.text
            if found.get("href"):
                return found.get("href")
    return ""


def parse_feed(data: bytes) -> list[dict]:
    """RSS 2.0 or Atom -> [{title, link, date, html}]. Lenient: falls back to regex."""
    ns = {"content": "http://purl.org/rss/1.0/modules/content/", "atom": "http://www.w3.org/2005/Atom"}
    items = []
    try:
        root = ET.fromstring(data)
        nodes = root.findall(".//item") or root.findall(".//atom:entry", ns)
        for it in nodes:
            title = _text(it, "title", "atom:title".replace("atom:", "{%s}" % ns["atom"]))
            link = _text(it, "link", "{%s}link" % ns["atom"])
            date = _text(it, "pubDate", "{%s}updated" % ns["atom"], "{%s}published" % ns["atom"])
            body = _text(it, "{%s}encoded" % ns["content"], "description", "{%s}content" % ns["atom"], "{%s}summary" % ns["atom"])
            items.append({"title": html.unescape(title or "").strip(), "link": (link or "").strip(), "date": date, "html": body or ""})
        return items
    except ET.ParseError:
        pass
    s = data.decode("utf-8", "replace")
    for block in re.findall(r"<item\b.*?</item>", s, re.S | re.I):
        def tag(t):
            m = re.search(r"<%s\b[^>]*>(.*?)</%s>" % (t, t), block, re.S | re.I)
            v = m.group(1) if m else ""
            return re.sub(r"^<!\[CDATA\[(.*)\]\]>$", r"\1", v.strip(), flags=re.S)
        items.append({"title": html.unescape(tag("title")), "link": tag("link"), "date": tag("pubDate"),
                      "html": tag("content:encoded") or html.unescape(tag("description"))})
    return items


def parse_date(s: str) -> datetime | None:
    if not s:
        return None
    try:
        d = email.utils.parsedate_to_datetime(s)
    except (TypeError, ValueError):
        try:
            d = datetime.fromisoformat(s.strip().replace("Z", "+00:00"))
        except ValueError:
            return None
    return d if d.tzinfo else d.replace(tzinfo=timezone.utc)


def country_of(src: dict, text: str) -> str | None:
    if src["country"]:
        return src["country"]
    nl, it = bool(NL_RE.search(text)), bool(IT_RE.search(text))
    if nl and not it:
        return "NL"
    if it and not nl:
        return "IT"
    return None


# --------------------------------------------------------------------------
# Polite HTTP

class Fetcher:
    def __init__(self, state: dict, log):
        self.state = state
        self.log = log
        self.robots: dict[str, urllib.robotparser.RobotFileParser | None] = {}
        self.last_hit: dict[str, float] = {}

    def _wait(self, host: str) -> None:
        last = self.last_hit.get(host)
        if last is not None:
            gap = random.uniform(*DELAY_RANGE) - (time.monotonic() - last)
            if gap > 0:
                time.sleep(gap)
        self.last_hit[host] = time.monotonic()

    def _open(self, url: str, headers: dict) -> tuple[int, dict, bytes]:
        host = urllib.parse.urlsplit(url).netloc
        self._wait(host)
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept-Language": "nl,it;q=0.8,en;q=0.5", **headers})
        try:
            with urllib.request.urlopen(req, timeout=TIMEOUT) as r:
                return r.status, dict(r.headers), r.read(MAX_BYTES)
        except urllib.error.HTTPError as e:
            return e.code, dict(e.headers or {}), b""

    def cooling(self, host: str) -> bool:
        until = self.state.setdefault("cooldown", {}).get(host)
        return bool(until) and datetime.fromisoformat(until) > now()

    def allowed(self, url: str) -> bool:
        parts = urllib.parse.urlsplit(url)
        host = parts.netloc
        if host not in self.robots:
            rp = urllib.robotparser.RobotFileParser()
            try:
                status, _, body = self._open(f"{parts.scheme}://{host}/robots.txt", {})
            except Exception as e:  # network trouble: be conservative, skip this host this run
                self.log(f"  robots.txt for {host} unreachable ({e.__class__.__name__}); skipping host")
                self.robots[host] = None
                return False
            if status >= 500:
                self.robots[host] = None
            elif status >= 400:
                rp.parse([])  # no robots.txt = everything allowed
                self.robots[host] = rp
            else:
                rp.parse(body.decode("utf-8", "replace").splitlines())
                self.robots[host] = rp
        rp = self.robots[host]
        return bool(rp) and rp.can_fetch(USER_AGENT, url)

    def get(self, url: str, conditional: bool = True) -> tuple[str, bytes | None]:
        """Returns (status_word, body). status_word: ok / unchanged / blocked-robots / cooldown / http-NNN / error."""
        host = urllib.parse.urlsplit(url).netloc
        if self.cooling(host):
            return "cooldown", None
        if not self.allowed(url):
            return ("blocked-robots" if self.robots.get(host) else "robots-unavailable"), None
        cache = self.state.setdefault("http", {}).get(url, {}) if conditional else {}
        headers = {}
        if cache.get("etag"):
            headers["If-None-Match"] = cache["etag"]
        if cache.get("modified"):
            headers["If-Modified-Since"] = cache["modified"]
        try:
            status, h, body = self._open(url, headers)
        except Exception as e:
            return f"error: {e.__class__.__name__}", None
        if status == 304:
            return "unchanged", None
        if status in (403, 429, 503):
            self.state["cooldown"][host] = (now() + timedelta(hours=HOST_COOLDOWN_HOURS)).isoformat()
            return f"http-{status} (pausing this site for {HOST_COOLDOWN_HOURS} h)", None
        if status >= 400:
            return f"http-{status}", None
        h = {k.lower(): v for k, v in h.items()}
        self.state["http"][url] = {k: v for k, v in (("etag", h.get("etag")), ("modified", h.get("last-modified"))) if v}
        return "ok", body


# --------------------------------------------------------------------------
# Main

def now() -> datetime:
    return datetime.now(timezone.utc)


def load_json(path: Path, default):
    try:
        return json.loads(path.read_text("utf-8"))
    except (FileNotFoundError, json.JSONDecodeError):
        return default


def pdf_text(body: bytes) -> str:
    try:
        from pypdf import PdfReader  # optional; installed in the GitHub workflow
    except ImportError:
        return ""
    try:
        reader = PdfReader(io.BytesIO(body))
        return "\n".join((pg.extract_text() or "") for pg in reader.pages[:15])
    except Exception:
        return ""


def crawl_links(src: dict, raw: str) -> list[str]:
    """Offer subpages and T&C PDFs linked from a Samsung offer page."""
    prefix = src["crawl"]
    links = set()
    for m in re.finditer(r"""href=["']([^"'#]+)["']""", raw, re.I):
        u = html.unescape(m.group(1)).split("?")[0]
        if u.startswith("//"):
            u = "https:" + u
        elif u.startswith("/"):
            u = "https://www.samsung.com" + u
        if not u.startswith("https://"):
            continue
        host = urllib.parse.urlsplit(u).netloc
        if u.lower().endswith(".pdf") and host.endswith("samsung.com"):
            links.add(u)
        elif host == "www.samsung.com" and urllib.parse.urlsplit(u).path.startswith(prefix) and u.rstrip("/") != src["url"].rstrip("/"):
            links.add(u if u.endswith("/") else u + "/")
    return sorted(links)


def extract_items(src: dict, url: str, body: bytes, title_fallback: str) -> list[dict]:
    if url.lower().endswith(".pdf"):
        name = urllib.parse.unquote(url.rsplit("/", 1)[-1])
        return [{"title": "Terms: " + name, "link": url, "date": None, "text": pdf_text(body), "html": ""}]
    raw = body.decode("utf-8", "replace")
    m = re.search(r"<title[^>]*>(.*?)</title>", raw, re.S | re.I)
    return [{"title": html.unescape(m.group(1)).strip() if m else title_fallback, "link": url, "date": None, "html": raw}]


def scan_source(src: dict, fetcher: Fetcher, log) -> tuple[dict, list[dict], list[dict]]:
    """Returns (source_status, hits, tips)."""
    # Crawled pages are always fetched in full: an "unchanged" answer would leave no links to follow.
    status, body = fetcher.get(src["url"], conditional=not src.get("crawl"))
    report = {"id": src["id"], "name": src["name"], "country": src["country"] or "NL/IT", "status": status, "items": 0}
    hits, tips = [], []
    if body is None:
        return report, hits, tips
    cutoff = now() - timedelta(days=MAX_ITEM_AGE_DAYS)
    if src["kind"] == "rss":
        items = parse_feed(body)
        if not items:
            report["status"] = "ok, but no items (feed address may have changed)"
    else:
        items = extract_items(src, src["url"], body, src["name"])
        if src.get("crawl"):
            links = crawl_links(src, items[0]["html"])
            pos = fetcher.state.setdefault("crawl", {}).get(src["id"], 0) % max(len(links), 1)
            batch = (links[pos:] + links[:pos])[:CRAWL_PAGES_PER_RUN]
            fetcher.state["crawl"][src["id"]] = pos + len(batch)
            fetched = 0
            for u in batch:
                st, b = fetcher.get(u)
                if b is not None:
                    items += extract_items(src, u, b, src["name"])
                    fetched += 1
            report["crawled"] = f"{fetched} of {len(links)} linked pages this run"
    report["items"] = len(items)
    today_iso = now().date().isoformat()
    for it in items:
        d = parse_date(it["date"] or "")
        if d and d < cutoff:
            continue
        text = it.get("text") or html_to_text(it["html"])
        whole = it["title"] + "\n" + text
        if SWISS_RE.search(it["title"]):
            continue
        if not SAMSUNG_RE.search(whole):
            continue
        country = country_of(src, whole)
        if country not in ("NL", "IT"):
            continue
        link = it["link"] if it["link"].startswith("http") else src["url"]
        found = find_codes(it["title"], text)
        if it["html"] and src["kind"] == "html":
            found += [j for j in find_json_codes(it["html"]) if j["code"] not in {f["code"] for f in found}]
        for f in found:
            if f.get("expires") and f["expires"] < today_iso:
                continue  # already ended (old terms pages are full of these)
            hits.append({**f, "country": country, "source": src["name"], "title": it["title"][:160], "url": link,
                         "published": d.isoformat() if d else None})
        if PERSONAL_RE.search(whole) and S26U_RE.search(whole) or (PERSONAL_RE.search(whole) and src["id"].startswith("samsung")):
            tips.append({"country": country, "source": src["name"], "title": it["title"][:160], "url": link,
                         "context": snippet(next((p for p in paragraphs(whole) if PERSONAL_RE.search(p)), ""), "", 200)})
    return report, hits, tips


def merge(codes_doc: dict, hits: list[dict], tips: list[dict], run_at: str) -> list[dict]:
    """Merge hits into the stored list; return the newly discovered codes."""
    by_key = {(c["code"], c["country"]): c for c in codes_doc.get("codes", [])}
    new = []
    for h in hits:
        key = (h["code"], h["country"])
        src = {"name": h["source"], "title": h["title"], "url": h["url"], "published": h["published"]}
        c = by_key.get(key)
        if c is None:
            c = {"code": h["code"], "country": h["country"], "firstSeen": run_at, "lastSeen": run_at,
                 "s26Ultra": h["s26"], "prices": h["prices"], "context": h["context"], "sources": [src],
                 "type": h.get("type") or "checkout", "discount": h.get("discount"), "expires": h.get("expires")}
            by_key[key] = c
            new.append(c)
        else:
            c["lastSeen"] = run_at
            c["s26Ultra"] = c.get("s26Ultra") or h["s26"]
            c["prices"] = sorted(set(c.get("prices", []) + h["prices"]))[:6]
            if not c.get("manual"):
                c["discount"] = c.get("discount") or h.get("discount")
                c["expires"] = max(filter(None, [c.get("expires"), h.get("expires")]), default=None)
                if c.get("type") in (None, "checkout") and h.get("type"):
                    c["type"] = h["type"]
            if all(s["url"] != src["url"] for s in c["sources"]):
                c["sources"] = ([src] + c["sources"])[:5]
    cutoff = (now() - timedelta(days=KEEP_CODE_DAYS)).isoformat()
    gone = (now() - timedelta(days=DROP_EXPIRED_AFTER_DAYS)).date().isoformat()
    today = now().date().isoformat()
    codes = [c for c in by_key.values() if (c["lastSeen"] >= cutoff or c.get("manual")) and not (c.get("expires") and c["expires"] < gone)]
    for c in codes:
        c["expired"] = bool(c.get("expires") and c["expires"] < today)
    codes.sort(key=lambda c: (c["firstSeen"], c["s26Ultra"]), reverse=True)
    codes_doc["codes"] = codes[:150]

    old_tips = {t["url"]: t for t in codes_doc.get("tips", [])}
    for t in tips:
        old_tips.setdefault(t["url"], {**t, "firstSeen": run_at})
    codes_doc["tips"] = sorted(old_tips.values(), key=lambda t: t["firstSeen"], reverse=True)[:20]
    return new


def apply_known(codes_doc: dict, run_at: str) -> None:
    """Add or update the hand-maintained codes from known-codes.json. Their fields win over guesses."""
    known = load_json(KNOWN_FILE, {"codes": []}).get("codes", [])
    by_key = {(c["code"], c["country"]): c for c in codes_doc.get("codes", [])}
    for k in known:
        key = (k["code"].upper(), k["country"])
        c = by_key.get(key) or {"code": key[0], "country": key[1], "firstSeen": k.get("added") or run_at, "sources": [], "prices": []}
        src = {"name": k.get("source") or "Added by hand", "title": k.get("title") or k.get("note") or "", "url": k.get("url") or "", "published": None}
        c.update({"lastSeen": run_at, "manual": True, "type": k.get("type", "checkout"), "discount": k.get("discount"),
                  "expires": k.get("expires"), "verified": bool(k.get("verified")), "s26Ultra": bool(k.get("s26Ultra", c.get("s26Ultra"))),
                  "context": k.get("note") or c.get("context", "")})
        if all(s.get("url") != src["url"] or s.get("name") != src["name"] for s in c["sources"]):
            c["sources"] = [src] + c["sources"][:4]
        by_key[key] = c
    codes_doc["codes"] = list(by_key.values())


def open_issue(new: list[dict], log) -> None:
    token, repo = os.environ.get("GITHUB_TOKEN"), os.environ.get("GITHUB_REPOSITORY")
    if not (token and repo and new):
        return
    flag = {"NL": "🇳🇱", "IT": "🇮🇹"}
    lines = ["New Samsung codes spotted on public sites. They are not tested: try them in the basket yourself.", ""]
    for c in new:
        s = c["sources"][0]
        extra = (" · mentions S26 Ultra" if c["s26Ultra"] else "") + (f" · {c['discount']}" if c.get("discount") else "") \
            + (f" · ends {c['expires']}" if c.get("expires") else "") + (" · benefits store" if c.get("type") == "benefits" else "") \
            + (" · students" if c.get("type") == "student" else "")
        lines.append(f"- {flag.get(c['country'], '')} **`{c['code']}`**{extra} — [{s['name']}: {s['title']}]({s['url']})")
        lines.append(f"  > {c['context']}")
    lines += ["", f"Full list: https://{repo.split('/')[0].lower()}.github.io/{repo.split('/')[1]}/#promos"]
    title = "New code" + ("s" if len(new) > 1 else "") + ": " + ", ".join(c["code"] for c in new[:5]) + ("…" if len(new) > 5 else "")
    req = urllib.request.Request(
        f"https://api.github.com/repos/{repo}/issues", method="POST",
        data=json.dumps({"title": title, "body": "\n".join(lines)}).encode(),
        headers={"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json", "User-Agent": USER_AGENT})
    try:
        urllib.request.urlopen(req, timeout=TIMEOUT).read()
        log(f"Opened an issue for {len(new)} new code(s)")
    except Exception as e:
        log(f"Could not open the issue: {e}")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--dry-run", action="store_true", help="don't write files or open issues")
    ap.add_argument("--only", help="comma-separated source ids to run")
    args = ap.parse_args(argv)
    log = lambda m: print(m, flush=True)

    state = load_json(STATE_FILE, {})
    codes_doc = load_json(CODES_FILE, {"codes": [], "tips": []})
    fetcher = Fetcher(state, log)
    run_at = now().replace(microsecond=0).isoformat()

    sources = SOURCES
    if args.only:
        wanted = set(args.only.split(","))
        sources = [s for s in SOURCES if s["id"] in wanted]
    # Interleave hosts so the per-host pause rarely makes us wait.
    random.shuffle(sources)

    reports, hits, tips = [], [], []
    for src in sources:
        try:
            rep, h, t = scan_source(src, fetcher, log)
        except Exception as e:  # one broken source must never stop the rest
            rep, h, t = {"id": src["id"], "name": src["name"], "country": src["country"] or "NL/IT", "status": f"error: {e.__class__.__name__}", "items": 0}, [], []
        log(f"{src['name']:<26} {rep['status']:<40} items={rep['items']:<4} codes={len(h)}")
        reports.append(rep)
        hits += h
        tips += t

    apply_known(codes_doc, run_at)
    new = merge(codes_doc, hits, tips, run_at)
    codes_doc["lastRun"] = run_at
    codes_doc["countries"] = ["NL", "IT"]
    codes_doc["sources"] = sorted(reports, key=lambda r: r["name"])
    log(f"\n{len(hits)} code mentions, {len(new)} new code(s): {', '.join(c['code'] for c in new) or '-'}")

    if args.dry_run:
        return 0
    CODES_FILE.write_text(json.dumps(codes_doc, ensure_ascii=False, indent=2) + "\n", "utf-8")
    STATE_FILE.write_text(json.dumps(state, indent=2, sort_keys=True) + "\n", "utf-8")
    open_issue(new, log)
    return 0


if __name__ == "__main__":
    sys.exit(main())
