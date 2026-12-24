#!/usr/bin/env python3
"""Read the Galaxy S26 Ultra 512GB/1TB prices for every colour from Samsung's own
shop pages (NL, IT, BE, DE) and store them in deals.json.
One polite request per country. Prints CHANGE lines when a price moved.
Run before tools/validate.py:  python3 tools/samsung_prices.py"""
import datetime, json, pathlib, re, subprocess, sys, time

ROOT = pathlib.Path(__file__).resolve().parent.parent
URL = "https://www.samsung.com/{}/smartphones/galaxy-s26-ultra/buy/"
SHOPS = {"NL": "Samsung NL", "IT": "Samsung Italy", "BE": "Samsung Belgium", "DE": "Samsung Germany"}
COLOURS = {"ZD": "Pink Gold", "ZS": "Silver Shadow", "ZV": "Cobalt Violet", "LB": "Sky Blue", "ZK": "Black", "ZW": "White"}
STORAGE = {"G": "512GB", "H": "1TB"}
# Combined prices in the Deals list: shop name -> (country, share of the price left, last day)
STACKS = {
    "Samsung: bundle 15% + XMAS26 + your personal code": ("NL", .8 * .85 * .9, "2026-12-31"),
    "Samsung: bundle 15% + code XMAS26": ("NL", .8 * .85, "2026-12-31"),
    "Samsung: code XMAS26 only": ("NL", .8, "2026-12-31"),
    "Samsung Italy: code TUTTOANDROID4U + Gift Card 5%": ("IT", .9 * .95, "2026-12-28"),
}


def parse(page):
    """{(storage, colour): price or None} from the page's structured data."""
    found = {}
    for block in re.findall(r"<script[^>]*ld\+json[^>]*>(.*?)</script>", page, flags=re.S):
        try:
            data = json.loads(block)
        except ValueError:
            continue
        for obj in data if isinstance(data, list) else [data]:
            for v in (obj.get("hasVariant") or []) if isinstance(obj, dict) else []:
                m = re.match(r"SM-S948B(ZD|ZS|ZV|LB|ZK|ZW)([GH])", v.get("sku") or "")
                if not m:
                    continue
                offer = v.get("offers") or {}
                try:
                    price = float(offer.get("price"))
                except (TypeError, ValueError):
                    price = None
                if price is not None and not 300 < price < 4000:
                    price = None
                found[(STORAGE[m[2]], COLOURS[m[1]])] = price
    return found


def fetch(cc):
    r = subprocess.run(["curl", "-sS", "-m", "40", "--compressed", "--fail", "-A", "Mozilla/5.0 (compatible; s26-radar price check)",
                        URL.format(cc.lower())], capture_output=True)
    if r.returncode:
        raise RuntimeError(r.stderr.decode(errors="replace").strip()[:200])
    return r.stdout.decode("utf-8", "replace")


def main():
    path = ROOT / "deals.json"
    d = json.loads(path.read_text(encoding="utf-8"))
    now = datetime.datetime.now().astimezone()
    today = now.date().isoformat()
    rows = d["colourBoard"]["rows"]
    last = d.setdefault("samsungPrices", {})
    live, failed = {}, []
    for cc, shop in SHOPS.items():
        try:
            got = parse(fetch(cc))
            if not any(got.values()):
                raise RuntimeError("no prices on the page")
        except Exception as e:
            failed.append(cc)
            print(f"FAILED {cc}: {e}")
            continue
        live[cc] = got
        rows[:] = [r for r in rows if r["shop"] != shop]
        for (st, col), price in got.items():
            key = f"{cc} {st} {col}"
            old = last.get(key)
            if key in last and old != price:
                print(f"CHANGE {key}: {old} -> {price}")
                d.setdefault("samsungLog", []).insert(0, {"at": now.isoformat(timespec="seconds"), "what": key, "from": old, "to": price})
            last[key] = price
            if price:
                rows.append({"country": cc, "shop": shop, "url": URL.format(cc.lower()), "storage": st, "colour": col, "price": price,
                             "checked": today, "note": "Read from Samsung's shop. Before codes and bundle."})
        for st in ("512GB", "1TB"):
            vals = {c: p for (s, c), p in got.items() if s == st}
            print(cc, st, ", ".join(f"{c} {p or 'not for sale'}" for c, p in vals.items()))
        time.sleep(2)
    d["samsungLog"] = d.get("samsungLog", [])[:60]
    keep = []
    for p in d["prices"]:
        stack = STACKS.get(p["shop"])
        if stack and today > stack[2]:
            print("ENDED", p["shop"], p["storage"])
            continue
        if stack and stack[0] in live:
            opts = {c: v for (s, c), v in live[stack[0]].items() if s == p["storage"] and v}
            if opts:
                base = min(opts.values())
                p["price"] = round(base * stack[1], 2)
                p["checked"] = today
                p["note"] = (f"Samsung's shop price is €{base:,.0f} ({', '.join(c for c, v in opts.items() if v == base)}). "
                             "Calculated with every discount in the title. Phone only, extras not included.")
        keep.append(p)
    d["prices"] = keep
    d["colourBoard"]["updated"] = now.isoformat(timespec="seconds")
    path.write_text(json.dumps(d, indent=2, ensure_ascii=False), encoding="utf-8")
    return 1 if len(failed) == len(SHOPS) else 0


if __name__ == "__main__":
    sys.exit(main())
