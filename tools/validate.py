#!/usr/bin/env python3
"""Check deals.json has every field the app needs, then copy it into the
backup copy inside index.html (used when the app can't load deals.json).
Run before every commit: python3 tools/validate.py"""
import json, re, sys, pathlib
root = pathlib.Path(__file__).resolve().parent.parent
d = json.loads((root / "deals.json").read_text(encoding="utf-8"))
errors = []
need = {
    "prices": ["country", "site", "shop", "storage", "price", "sellerType", "url", "checked"],
    "promos": ["title", "country", "kind", "status", "detail"],
    "alerts": ["at", "level", "text"],
    "codes": ["code", "country", "type", "firstSeen", "sources"],
}
for top in ["target", "lastChecked", "budget", "listPrice512", "listPrice1tb", "prices", "promos", "alerts", "history"]:
    if top not in d:
        errors.append("missing top-level field: " + top)
for sec, fields in need.items():
    for i, item in enumerate(d.get(sec, [])):
        miss = [f for f in fields if item.get(f) in (None, "", [])]
        if miss:
            errors.append(f"{sec}[{i}] {item.get('title') or item.get('site') or item.get('code') or ''}: missing {', '.join(miss)}")
for i, p in enumerate(d.get("prices", [])):
    if not isinstance(p.get("price"), (int, float)):
        errors.append(f"prices[{i}] price is not a number")
    if p.get("storage") not in ("512GB", "1TB"):
        errors.append(f"prices[{i}] storage must be 512GB or 1TB")
    if p.get("sellerType") not in ("shop", "samsung", "marketplace", "listprice"):
        errors.append(f"prices[{i}] unknown sellerType {p.get('sellerType')}")
for i, p in enumerate(d.get("promos", [])):
    if p.get("status") not in ("active", "check", "expired"):
        errors.append(f"promos[{i}] status must be active, check or expired")
for i, c in enumerate(d.get("codes", [])):
    if str(c.get("code", "")).upper() == "XMAS":
        errors.append("codes: XMAS is a corporate benefits-store code and must not be listed")
for i, r in enumerate(d.get("colourBoard", {}).get("rows", [])):
    miss = [f for f in ("country", "shop", "url", "storage", "colour", "checked") if not r.get(f)]
    if miss or not isinstance(r.get("price"), (int, float)):
        errors.append(f"colourBoard.rows[{i}] {r.get('shop')}: missing {', '.join(miss) or 'price'}")
    if r.get("colour") not in ("Pink Gold", "Silver Shadow", "Cobalt Violet", "Sky Blue", "Black", "White") or r.get("storage") not in ("512GB", "1TB"):
        errors.append(f"colourBoard.rows[{i}] unknown colour or storage")
if errors:
    print("deals.json problems:\n- " + "\n- ".join(errors))
    sys.exit(1)
html_path = root / "index.html"
html = html_path.read_text(encoding="utf-8")
blob = json.dumps(d, indent=2, ensure_ascii=False).replace("</", "<\\/")
new, n = re.subn(r'(<script id="deals-data" type="application/json">)(.*?)(</script>)',
                 lambda m: m.group(1) + "\n" + blob + "\n" + m.group(3), html, count=1, flags=re.S)
if n != 1:
    print("couldn't find the backup copy in index.html"); sys.exit(1)
if new != html:
    html_path.write_text(new, encoding="utf-8")
print(f"OK: {len(d['prices'])} prices, {len(d['promos'])} promos, {len(d.get('codes', []))} codes; backup copy in index.html updated")
