"""Checks the code detector on real sentences from Dutch and Italian deal articles.

Run:  python3 -m unittest scripts/test_code_hunter.py
"""
import sys
import unittest
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import code_hunter as ch  # noqa: E402


def codes(title, text):
    return sorted(h["code"] for h in ch.find_codes(title, text))


class FindCodes(unittest.TestCase):
    def test_dutch(self):
        self.assertEqual(codes("Samsung Galaxy S26 Ultra nu scherp geprijsd",
                               "Gebruik je uiterlijk 27 april de kortingscode GALAXYAPRIL, dan ontvang je tot 400 euro korting op de S26-serie."),
                         ["GALAXYAPRIL"])
        self.assertEqual(codes("Samsung deals", "Je ruilt een oud apparaat in voor een extra inruilbonus met de kortingscode UPGRADE2, wat boven op de dagwaarde komt."),
                         ["UPGRADE2"])

    def test_english_about_nl(self):
        self.assertEqual(codes("Galaxy S26 deals Netherlands",
                               "Samsung Netherlands is offering Galaxy S26 discounts of up to €400 with the code B2S2026, depending on model."),
                         ["B2S2026"])
        self.assertEqual(codes("Galaxy S26 Ultra deal", "On top of that, you can apply the coupon code SCOORTING for another €100 discount."),
                         ["SCOORTING"])

    def test_italian(self):
        self.assertEqual(codes("Samsung Galaxy S26 torna in sconto",
                               "Grazie al codice voucher NEWGALAXY10, puoi ottenere uno sconto del 10% sul prezzo di tutti i modelli."),
                         ["NEWGALAXY10"])
        self.assertEqual(codes("Offerte Samsung Shop", "Sul Samsung Shop ufficiale, inserendo il codice PLUS400 si ottengono 400€ di sconto immediato."),
                         ["PLUS400"])
        self.assertEqual(codes("Samsung Galaxy S26", "Digitando il coupon TUTTOANDROIDOFF nel campo dedicato potete ottenere uno sconto di 300 euro su Galaxy S26 Ultra."),
                         ["TUTTOANDROIDOFF"])
        self.assertEqual(codes("Samsung Galaxy S26 in offerta", "utilizzando il codice promozionale S26WEEKEND durante l'acquisto tramite Samsung Shop App."),
                         ["S26WEEKEND"])

    def test_s26_ultra_and_price(self):
        h = ch.find_codes("Samsung Galaxy S26 Ultra 256GB", "Samsung Galaxy S26 Ultra a 865€ invece di 1499€. Usa il coupon GALAXY200")[0]
        self.assertEqual(h["code"], "GALAXY200")
        self.assertTrue(h["s26"])
        self.assertIn(865, h["prices"])

    def test_other_brand_ad_ignored(self):
        # A Honor ad inside a Samsung article
        self.assertEqual(codes("Offerte Samsung Galaxy S26", "HONOR Magic V6, 16GB+512GB HiHonor Fino 5 omaggi + Coupon -700€: AATG700"), [])

    def test_not_codes(self):
        self.assertEqual(codes("Samsung", "Galaxy S26 Ultra (codice modello SM-S948B) sul sito Samsung."), [])
        self.assertEqual(codes("Samsung", "Code 2026 Samsung Galaxy"), [])
        self.assertEqual(codes("Samsung", "Scan de QR code om de Samsung app te openen."), [])

    def test_swiss_dropped(self):
        self.assertEqual(codes("Samsung Pop-up", "Samsung am Polarzauber Zürich: mit dem Code POLARZAUBER, CHF 829."), [])

    def test_not_samsung(self):
        self.assertEqual(codes("Xiaomi 17 in offerta", "Usa il codice XIAOMI50 per lo sconto."), [])

    def test_json_codes(self):
        self.assertEqual([c["code"] for c in ch.find_json_codes('{"promoCode":"XMAS26","x":1}')], ["XMAS26"])


TODAY = datetime(2026, 12, 14, tzinfo=timezone.utc)


class Details(unittest.TestCase):
    def test_expiry(self):
        e = lambda t: ch.find_expiry(t, TODAY)
        self.assertEqual(e("Fino alle 9:00 del 29 dicembre 2026 sono attive le offerte"), "2026-12-29")
        self.assertEqual(e("Actieperiode: 01-07-2026 t.e.m. 21-07-2026. Ontvang 10% voordeel met BTS10."), "2026-07-21")
        self.assertEqual(e("Il codice sconto può essere utilizzato entro e non oltre il 22 febbraio 2026."), "2026-02-22")
        self.assertEqual(e("Valida dal 9 dicembre al 22 dicembre 2024"), "2024-12-22")
        self.assertEqual(e("Valid Through: December 20, 2026"), "2026-12-20")
        self.assertEqual(e("Kortingscode, loopt af op 31-12-2026"), "2026-12-31")
        self.assertEqual(e("Tot en met 30 november profiteer je van korting"), "2026-11-30")
        self.assertIsNone(e("Uitgebracht op 11 maart 2026 voor 1.399 euro"))

    def test_type(self):
        self.assertEqual(ch.code_type("Inserendo, in fase di acquisto su Samsung Partners Reward, il codice promo FESTIVAL"), "benefits")
        self.assertEqual(ch.code_type("Koop de kortingscode met 500 ING punten"), "benefits")
        self.assertEqual(ch.code_type("Accedi a Samsung Student e inserisci il codice TEAM"), "student")
        self.assertEqual(ch.code_type("Sul Samsung Shop Online usa il codice GALAXY4U"), "checkout")

    def test_discount(self):
        self.assertEqual(ch.find_discount("Il codice GALAXY4U permette di ottenere il 10% di sconto extra", "GALAXY4U"), "10%")
        self.assertEqual(ch.find_discount("met de code GALAXYMAY nog eens 50 euro korting", "GALAXYMAY"), "€50")

    def test_full_hit_has_details(self):
        h = ch.find_codes("Samsung Galaxy S26 Ultra", "Inserendo il codice NATALE15 ottieni il 15% di sconto su Galaxy S26 Ultra, fino al 31 dicembre 2026.", TODAY)[0]
        self.assertEqual((h["code"], h["discount"], h["expires"], h["type"]), ("NATALE15", "15%", "2026-12-31", "checkout"))

    def test_crawl_links(self):
        src = {"crawl": "/nl/offer/", "url": "https://www.samsung.com/nl/offer/"}
        raw = ('<a href="/nl/offer/holiday/">x</a><a href="https://www.samsung.com/nl/offer/">self</a>'
               '<a href="//images.samsung.com/is/content/samsung/assets/nl/actievoorwaarden/26-300_NL.pdf">t&c</a>'
               '<a href="/nl/smartphones/">no</a><a href="https://evil.example/x.pdf">no</a>')
        self.assertEqual(ch.crawl_links(src, raw), [
            "https://images.samsung.com/is/content/samsung/assets/nl/actievoorwaarden/26-300_NL.pdf",
            "https://www.samsung.com/nl/offer/holiday/"])


class Feeds(unittest.TestCase):
    RSS = b"""<?xml version="1.0"?><rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel>
    <item><title>Samsung Galaxy S26 Ultra: nieuwe actie</title><link>https://example.nl/a</link>
    <pubDate>%s</pubDate><description>kort</description>
    <content:encoded><![CDATA[<p>Bij Samsung krijg je met de actiecode WINTER26 extra korting op de Galaxy S26 Ultra, nu 899 euro.</p>
    <p>Vraag ook je persoonlijke kortingscode aan via de pop-up.</p>]]></content:encoded></item>
    <item><title>Old one</title><link>https://example.nl/b</link><pubDate>Mon, 03 Mar 2025 10:00:00 +0000</pubDate>
    <description>Samsung kortingscode OLDCODE1</description></item>
    </channel></rss>"""

    def test_feed_parse_and_scan(self):
        stamp = datetime.now(timezone.utc).strftime("%a, %d %b %Y %H:%M:%S +0000")
        body = self.RSS % stamp.encode()
        items = ch.parse_feed(body)
        self.assertEqual(len(items), 2)

        class FakeFetcher:
            def get(self, url, conditional=True):
                return "ok", body
        src = {"id": "t", "name": "Test", "country": "NL", "kind": "rss", "url": "https://example.nl/feed"}
        rep, hits, tips = ch.scan_source(src, FakeFetcher(), print)
        self.assertEqual([h["code"] for h in hits], ["WINTER26"])  # OLDCODE1 is too old
        self.assertTrue(hits[0]["s26"])
        self.assertEqual(len(tips), 1)

    def test_expired_codes_skipped(self):
        body = (b'<html><title>Samsung Galaxy offerte</title><p>Samsung: codice sconto LOVE10 valido dal 9 febbraio 2026 '
                b'al 22 febbraio 2026 su Galaxy S26.</p><p>Samsung: usa il codice NATALE15, fino al 31 dicembre 2099.</p></html>')

        class FakeFetcher:
            state = {}
            def get(self, url, conditional=True):
                return "ok", body
        src = {"id": "t", "name": "Test", "country": "IT", "kind": "html", "url": "https://example.it/"}
        rep, hits, tips = ch.scan_source(src, FakeFetcher(), print)
        self.assertEqual([h["code"] for h in hits], ["NATALE15"])

    def test_known_codes(self):
        doc = {"codes": [], "tips": []}
        now = ch.now().isoformat()
        ch.apply_known(doc, now)
        ch.merge(doc, [], [], now)
        codes = {c["code"]: c for c in doc["codes"]}
        self.assertEqual(codes["XMAS"]["type"], "benefits")
        self.assertTrue(codes["XMAS"]["verified"])

    def test_merge(self):
        doc = {"codes": [], "tips": []}
        hit = {"code": "WINTER26", "country": "NL", "s26": True, "prices": [899], "context": "x", "source": "Test",
               "title": "t", "url": "https://example.nl/a", "published": None}
        now = ch.now().isoformat()
        self.assertEqual(len(ch.merge(doc, [hit], [], now)), 1)
        self.assertEqual(len(ch.merge(doc, [hit], [], now)), 0)  # seen before: not new again
        self.assertEqual(len(doc["codes"]), 1)


if __name__ == "__main__":
    unittest.main()
