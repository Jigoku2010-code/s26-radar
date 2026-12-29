#!/usr/bin/env python3
"""Pixel 10 Pro price radar.

Reads the price of a NEW Google Pixel 10 Pro (not XL, not Fold) from Dutch and
Italian shops and writes pixel.json, which the "Pixel" tab of the app shows.
It never touches deals.json or codes.json, so the S26 side can't be affected.

Same manners as code_hunter.py (it reuses its Fetcher): robots.txt, honest
User-Agent, pauses, and 24 h off for a site that refuses.

Run:  python3 scripts/pixel_radar.py [--dry-run]
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import urllib.request
from datetime import date, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from code_hunter import Fetcher, REPO_URL, TIMEOUT, USER_AGENT, load_json, now  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
DATA_FILE = ROOT / "pixel.json"
STATE_FILE = ROOT / ".pixel-state.json"
DEFAULT_TARGET = 630
KEEP_DAYS = 14          # drop a price that nobody could confirm for this long
FRESH_DAYS = 3          # older prices don't count as "best price"
SANE = (300, 1600)      # anything outside is a parsing mistake or an accessory

# kind "shopify": the shop's public product list. "page": structured data on a product page.
# strict: marketplace pages mix in refurbished phones, so "new" must be stated.
# buy: the shop's structured data always says "out of stock", so look for the
#   product's own main add-to-cart button instead (the pop-ups always contain a second one).
# tracker: a price comparison site, so stock is not known.
_EU = "https://www.euronics.it/telefonia/smartphone-e-cellulari/smartphone-dual-sim/google---pixel-10-pro-128gb-"
_BUY = r'HasServices"[^>]*data-pid="%s"[^>]*>\s*<span class="[^"]*text-uppercase[^"]*">\s*Aggiungi al carrello'
SOURCES = [
    {"id": "multibrand", "shop": "MultiBrand Project (San Giorgio a Cremano)", "country": "IT", "kind": "shopify",
     "url": "https://multibrandproject.it/collections/google-pixel-10/products.json?limit=250",
     "link": "https://multibrandproject.it/products/", "note": "Call 06 8635 8692 before you go."},
    {"id": "euronics-black", "shop": "Euronics", "country": "IT", "kind": "page", "url": _EU + "nero-ossidiana/252010604.html",
     "buy": _BUY % "252010604"},
    {"id": "euronics-grey", "shop": "Euronics", "country": "IT", "kind": "page", "url": _EU + "grigio-creta/252010605.html",
     "buy": _BUY % "252010605"},
    {"id": "euronics-silver", "shop": "Euronics", "country": "IT", "kind": "page", "url": _EU + "grigio-argento/252010606.html",
     "buy": _BUY % "252010606"},
    {"id": "coolblue", "shop": "Coolblue", "country": "NL", "kind": "page",
     "url": "https://www.coolblue.nl/product/972026/google-pixel-10-pro-128gb-grijs-5g.html"},
    {"id": "androidworld", "shop": "Androidworld (cheapest shop)", "country": "NL", "kind": "page", "tracker": True,
     "url": "https://androidworld.nl/google/pixel-10-pro/los-toestel/", "note": "Comparison site: check the seller."},
    {"id": "androidplanet", "shop": "Android Planet (cheapest shop)", "country": "NL", "kind": "page", "tracker": True,
     "url": "https://www.androidplanet.nl/google/pixel-10-pro/prijzen/128gb/", "note": "Comparison site: check the seller."},
]
# Left out on purpose: MediaWorld, MediaMarkt and Trovaprezzi refuse automated visits (403).

MODEL_RE = re.compile(r"pixel\s*10\s*pro\b(?!\s*(?:xl|fold))", re.I)
NOT_PHONE_RE = re.compile(r"\b(cover|custodia|hoesje|case|pellicola|screenprotector|vetro)\b", re.I)
USED_RE = re.compile(r"refurb|ricondizionat|usato|tweedekans|used|damaged|gebruikt", re.I)
STORAGE_RE = re.compile(r"\b(128\s*gb|256\s*gb|512\s*gb|1\s*tb)\b", re.I)


def storage(name: str) -> str:
    m = STORAGE_RE.search(name)
    return re.sub(r"\s", "", m[1]).upper() if m else "128GB"


def is_phone(name: str) -> bool:
    return bool(MODEL_RE.search(name) and not NOT_PHONE_RE.search(name) and not USED_RE.search(name))


def to_price(v):
    try:
        p = float(v)
    except (TypeError, ValueError):
        return None
    return p if SANE[0] <= p <= SANE[1] else None


def parse_shopify(body: bytes, src: dict) -> list[dict]:
    out = []
    for prod in json.loads(body).get("products", []):
        title = prod.get("title", "")
        if not is_phone(title):
            continue
        for v in prod.get("variants", []):
            price = to_price(v.get("price"))
            if price:
                out.append({"title": title, "storage": storage(title), "price": price,
                            "stock": "in" if v.get("available") else "out", "url": src["link"] + prod.get("handle", "")})
    return out


def _nodes(x):
    if isinstance(x, dict):
        yield x
        for v in x.values():
            yield from _nodes(v)
    elif isinstance(x, list):
        for v in x:
            yield from _nodes(v)


def parse_page(body: bytes, src: dict) -> list[dict]:
    """Cheapest new offer per storage size in the page's structured data."""
    text, best = body.decode("utf-8", "replace"), {}
    for block in re.findall(r"<script[^>]*ld\+json[^>]*>(.*?)</script>", text, flags=re.S | re.I):
        try:
            data = json.loads(block)
        except ValueError:
            continue
        for node in _nodes(data):
            name, offers = node.get("name"), node.get("offers")
            if not isinstance(name, str) or not offers or not is_phone(name):
                continue
            for o in offers if isinstance(offers, list) else [offers]:
                if not isinstance(o, dict) or o.get("priceCurrency", "EUR") != "EUR":
                    continue
                cond = str(o.get("itemCondition") or node.get("itemCondition") or "")
                if USED_RE.search(cond) or (src.get("strict") and "newcondition" not in cond.lower()):
                    continue
                price = to_price(o.get("price") if o.get("price") is not None else o.get("lowPrice"))
                if not price:
                    continue
                avail = str(o.get("availability") or "").lower()
                if src.get("buy"):
                    stock = "in" if re.search(src["buy"], text) else "out"
                elif src.get("tracker") or not avail:
                    stock = "unknown"
                else:
                    stock = "in" if re.search(r"instock|limitedavailability|onlineonly", avail) else "out"
                row = {"title": name, "storage": storage(name), "price": price, "stock": stock, "url": src["url"]}
                old = best.get(row["storage"])
                if not old or (row["stock"] == "out", price) < (old["stock"] == "out", old["price"]):
                    best[row["storage"]] = row
    return list(best.values())


def key(r: dict) -> str:
    return f"{r['source']}|{r['url']}|{r['storage']}"


def fresh(r: dict, today: date) -> bool:
    return today - date.fromisoformat(r["checked"][:10]) <= timedelta(days=FRESH_DAYS)


def best_row(rows: list[dict], today: date):
    ok = [r for r in rows if r["stock"] != "out" and fresh(r, today)]
    return min(ok, key=lambda r: r["price"]) if ok else None


def update(doc: dict, found: dict[str, list[dict]], unchanged: set[str], at: str) -> list[dict]:
    """Merge this run into doc. Returns the rows worth a phone notification."""
    today, target = date.fromisoformat(at[:10]), doc.setdefault("target", DEFAULT_TARGET)
    old = {key(r): r for r in doc.get("rows", [])}
    lows = [h["best"] for h in doc.get("history", [])]
    rows, events, ping = [], [], []
    for r in old.values():
        if r["source"] in found:
            continue                      # replaced below
        if r["source"] in unchanged:
            r["checked"] = at
        if today - date.fromisoformat(r["checked"][:10]) <= timedelta(days=KEEP_DAYS):
            rows.append(r)
    for src, items in found.items():
        for r in items:
            was = old.get(key(r))
            r["checked"] = at
            pinged = (was or {}).get("pinged")
            if r["stock"] == "out":
                pinged = None             # a restock should alert again
            elif r["price"] <= target:
                if pinged is None or r["price"] < pinged:
                    ping.append(r)
                    pinged = r["price"]
            else:
                pinged = None
            if pinged is not None:
                r["pinged"] = pinged
            what = f"{r['shop']} {r['storage']}"
            if was and was["stock"] == "out" and r["stock"] == "in":
                events.append({"at": at, "level": "restock", "text": f"{what} is back in stock at €{r['price']:g}.", "url": r["url"]})
            elif was and was["price"] != r["price"]:
                events.append({"at": at, "level": "drop" if r["price"] < was["price"] else "rise",
                               "text": f"{what}: €{was['price']:g} → €{r['price']:g}" + (" (sold out)." if r["stock"] == "out" else "."), "url": r["url"]})
            rows.append(r)
    rows.sort(key=lambda r: (r["stock"] == "out", r["price"]))
    doc["rows"] = rows
    b = best_row(rows, today)
    if b:
        hist = doc.setdefault("history", [])
        if hist and hist[-1]["date"] == at[:10]:
            if b["price"] < hist[-1]["best"]:
                hist[-1].update(best=b["price"], where=b["shop"])
        else:
            hist.append({"date": at[:10], "best": b["price"], "where": b["shop"]})
        doc["history"] = hist[-365:]
        if lows and b["price"] < min(lows):
            events.insert(0, {"at": at, "level": "new-low", "text": f"New lowest price: €{b['price']:g} at {b['shop']}.", "url": b["url"]})
    doc["events"] = (events + doc.get("events", []))[:30]
    return ping


def open_issue(rows: list[dict], log) -> None:
    token, repo = os.environ.get("GITHUB_TOKEN"), os.environ.get("GITHUB_REPOSITORY")
    if not (token and repo and rows and os.environ.get("GITHUB_REF") == "refs/heads/main"):
        return
    r = min(rows, key=lambda x: x["price"])
    lines = [f"- **€{x['price']:g}** · {x['storage']} · [{x['shop']}]({x['url']})"
             + (" · stock not confirmed" if x["stock"] != "in" else "") for x in rows]
    body = "New Pixel 10 Pro at or under your target. Check the seller and warranty before paying.\n\n" + "\n".join(lines) \
        + "\n\nhttps://jigoku2010-code.github.io/s26-radar/#pixel"
    req = urllib.request.Request(f"https://api.github.com/repos/{repo}/issues", method="POST",
                                 data=json.dumps({"title": f"Pixel 10 Pro for €{r['price']:g} at {r['shop']}", "body": body}).encode(),
                                 headers={"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json", "User-Agent": USER_AGENT})
    try:
        urllib.request.urlopen(req, timeout=TIMEOUT).read()
        log("Opened an issue (GitHub notification)")
    except Exception as e:
        log(f"Could not open the issue: {e}")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--dry-run", action="store_true", help="don't write files or open issues")
    args = ap.parse_args(argv)
    log = lambda m: print(m, flush=True)
    state, doc = load_json(STATE_FILE, {}), load_json(DATA_FILE, {})
    fetcher, at = Fetcher(state, log), now().replace(microsecond=0).isoformat()
    found, unchanged, report = {}, set(), []
    for src in SOURCES:
        try:
            status, body = fetcher.get(src["url"])
            if status == "ok":
                items = (parse_shopify if src["kind"] == "shopify" else parse_page)(body, src)
                for r in items:
                    r.update(source=src["id"], shop=src["shop"], country=src["country"], note=src.get("note", ""))
                if items:
                    found[src["id"]] = items
                else:
                    status = "no new Pixel 10 Pro on the page"
                    state.get("http", {}).pop(src["url"], None)   # read it in full next time
            elif status == "unchanged":
                unchanged.add(src["id"])
        except Exception as e:  # one broken shop must never stop the rest
            status = f"error: {e.__class__.__name__}"
        got = ", ".join(f"{r['storage']} €{r['price']:g} {r['stock']}" for r in found.get(src["id"], []))
        log(f"{src['id']:<16} {status:<36} {got}")
        report.append({"id": src["id"], "shop": src["shop"], "country": src["country"], "status": status})
    ping = update(doc, found, unchanged, at)
    doc.update(phone="Google Pixel 10 Pro", sources=report, lastRun=at)
    if found or unchanged:
        doc["lastChecked"] = at
    log(f"\n{len(found) + len(unchanged)}/{len(SOURCES)} shops read, {len(ping)} at or under €{doc['target']}")
    if args.dry_run:
        return 0
    DATA_FILE.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", "utf-8")
    STATE_FILE.write_text(json.dumps(state, indent=2, sort_keys=True) + "\n", "utf-8")
    open_issue(ping, log)
    return 0


if __name__ == "__main__":
    sys.exit(main())
