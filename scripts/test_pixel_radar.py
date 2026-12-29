import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pixel_radar as p


def page(*nodes):
    return "".join(f'<script type="application/ld+json">{json.dumps(n)}</script>' for n in nodes).encode()


def product(name, price, cond="NewCondition", avail="InStock"):
    return {"@type": "Product", "name": name, "offers": {"price": price, "priceCurrency": "EUR",
            "itemCondition": "https://schema.org/" + cond, "availability": "https://schema.org/" + avail}}


def row(price, stock="in", src="a"):
    return {"source": src, "shop": "Shop", "country": "IT", "url": "https://x/" + src, "storage": "128GB", "price": price, "stock": stock, "title": "t"}


SRC = {"url": "https://x", "link": "https://x/products/"}
T1, T2, T3 = ("2026-12-29T10:00:00+00:00", "2026-12-29T13:00:00+00:00", "2026-12-30T10:00:00+00:00")


class Parse(unittest.TestCase):
    def test_model(self):
        self.assertTrue(p.is_phone("Google Pixel 10 Pro 128Gb 5G - Obsidian - EU"))
        for bad in ("Google Pixel 10 Pro XL 256GB", "Google Pixel 10 128GB", "Google Pixel 9 Pro 128GB", "Pixel 10 Pro Fold",
                    "Cover per Google Pixel 10 Pro", "Google Pixel 10 Pro 128GB ricondizionato"):
            self.assertFalse(p.is_phone(bad), bad)

    def test_storage(self):
        self.assertEqual([p.storage(x) for x in ("Pixel 10 Pro 1TB 5G", "Pixel 10 Pro 256 Gb", "Pixel 10 Pro")], ["1TB", "256GB", "128GB"])

    def test_refurbished_is_dropped(self):
        self.assertEqual(p.parse_page(page(product("Google Pixel 10 Pro 128GB", 469, "RefurbishedCondition")), SRC), [])

    def test_strict_needs_new(self):
        n = product("Google Pixel 10 Pro 128GB", 600)
        del n["offers"]["itemCondition"]
        self.assertEqual(p.parse_page(page(n), {**SRC, "strict": True}), [])
        self.assertEqual(p.parse_page(page(n), SRC)[0]["price"], 600)

    def test_cheapest_and_stock(self):
        got = p.parse_page(page(product("Pixel 10 Pro 128 GB", 700), product("Pixel 10 Pro 128GB", 500, avail="OutOfStock"),
                                product("Pixel 10 Pro XL 256GB", 400)), SRC)
        self.assertEqual([(r["price"], r["stock"], r["storage"]) for r in got], [(700, "in", "128GB")])

    def test_tracker_low_price(self):
        n = {"name": "Google Pixel 10 Pro 128GB", "offers": {"lowPrice": "671.99", "priceCurrency": "EUR", "availability": "InStock"}}
        self.assertEqual(p.parse_page(page([n]), {**SRC, "tracker": True})[0]["stock"], "unknown")

    def test_buy_button_beats_structured_data(self):
        eu = next(x for x in p.SOURCES if x["id"] == "euronics-black")
        html = page(product("GOOGLE - PIXEL 10 PRO 128GB-Nero", 749, avail="OutOfStock"))
        self.assertEqual(p.parse_page(html, eu)[0]["stock"], "out")
        html += b'<button class="b productHasServices" data-pid="252010604"><span class="d-flex text-uppercase">Aggiungi al carrello</span></button>'
        self.assertEqual(p.parse_page(html, eu)[0]["stock"], "in")
        self.assertEqual(p.parse_page(html.replace(b'252010604', b'999'), eu)[0]["stock"], "out")
        self.assertEqual(p.parse_page(html.replace(b'text-uppercase', b'font-weight-bold'), eu)[0]["stock"], "out")
        self.assertEqual(p.parse_page(html.replace(b'Aggiungi al carrello', b'Avvisami'), eu)[0]["stock"], "out")

    def test_shopify(self):
        body = json.dumps({"products": [
            {"title": "Google Pixel 10 Pro 128Gb 5G - Obsidian - EU", "handle": "h", "variants": [{"price": "617.00", "available": False}]},
            {"title": "Google Pixel 10 Pro XL 256Gb", "handle": "x", "variants": [{"price": "807.00", "available": True}]}]}).encode()
        got = p.parse_shopify(body, SRC)
        self.assertEqual([(r["price"], r["stock"], r["url"]) for r in got], [(617.0, "out", "https://x/products/h")])


class Update(unittest.TestCase):
    def test_restock_alerts_once_then_again_after_selling_out(self):
        d = {}
        self.assertEqual(p.update(d, {"a": [row(617, "out")]}, set(), T1), [])
        self.assertNotIn("history", d)                       # sold out is never the best price
        self.assertEqual(len(p.update(d, {"a": [row(617)]}, set(), T2)), 1)
        self.assertEqual(d["events"][0]["level"], "restock")
        self.assertEqual(p.update(d, {"a": [row(617)]}, set(), T2), [])
        self.assertEqual(len(p.update(d, {"a": [row(600)]}, set(), T2)), 1)
        p.update(d, {"a": [row(600, "out")]}, set(), T2)
        self.assertEqual(len(p.update(d, {"a": [row(617)]}, set(), T3)), 1)

    def test_over_target_is_silent_and_target_is_kept(self):
        d = {"target": 700}
        self.assertEqual(p.update(d, {"a": [row(701)]}, set(), T1), [])
        self.assertEqual(len(p.update(d, {"a": [row(699)]}, set(), T2)), 1)
        self.assertEqual(d["target"], 700)

    def test_failed_shop_keeps_old_price_then_drops_it(self):
        d = {}
        p.update(d, {"a": [row(650)]}, set(), T1)
        p.update(d, {"b": [row(900, src="b")]}, set(), "2027-01-05T10:00:00+00:00")
        self.assertEqual(len(d["rows"]), 2)
        self.assertEqual(d["history"][-1]["best"], 900)      # the week-old 650 no longer counts
        p.update(d, {"b": [row(900, src="b")]}, set(), "2027-02-05T10:00:00+00:00")
        self.assertEqual(len(d["rows"]), 1)

    def test_unchanged_refreshes_date(self):
        d = {}
        p.update(d, {"a": [row(650)]}, set(), T1)
        p.update(d, {}, {"a"}, T3)
        self.assertEqual(d["rows"][0]["checked"], T3)


if __name__ == "__main__":
    unittest.main()
