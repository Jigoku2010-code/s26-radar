# S26 Radar

Deal tracker for the Samsung Galaxy S26 Ultra (512GB and 1TB) in the Netherlands, Italy, Germany, Belgium and Luxembourg.

- `index.html` is the app page. It loads `deals.json` every time it opens.
- `deals.json` holds the prices, promotions, alerts and price history. A scheduled Claude task updates it about every 2 hours.

Open it at https://jigoku2010-code.github.io/s26-radar/ once GitHub Pages is on.

## Code hunter

`scripts/code_hunter.py` looks for Samsung promo codes posted publicly on Dutch and Italian sites (Samsung newsrooms and offer pages, Pepper NL, Android Planet, Androidworld, TuttoAndroid, Smartworld, TecnoAndroid, Tom's Hardware Italia, HDblog, XiaomiToday, MondoMobileWeb, Smartphonology and Galaxyclub). Swiss posts are skipped.

- Runs every 3 hours on GitHub Actions (`.github/workflows/code-hunter.yml`), so requests come from GitHub, not from your own connection. You can also start it by hand under **Actions → Code hunter → Run workflow**.
- Also crawls every offer subpage on samsung.com/nl and /it and the terms-and-conditions PDFs they link to, where codes are stated word for word.
- For each code it records the type (checkout, benefits store or student), the discount and the end date when the text says them. Ended codes disappear a week after their end date.
- `known-codes.json` holds codes added by hand (for example ones you tested yourself). Edit it on GitHub to add or remove one; the next run puts it in the app.
- Writes what it finds to `codes.json`, shown under **Codes spotted** on the Promos tab. Each new code also opens a GitHub issue, which sends you a GitHub notification.
- Plays by the rules: follows robots.txt, identifies itself, makes one request per source per run with pauses in between, backs off for 24 h when a site refuses, never logs in and never tries codes at checkout.
- To add or remove a source, edit the `SOURCES` list at the top of the script. Tests: `python3 -m unittest scripts/test_code_hunter.py`.

## Pixel radar

`scripts/pixel_radar.py` tracks the price of a new Google Pixel 10 Pro in Dutch and Italian shops, shown on the **Pixel** tab.

- Runs every 3 hours on GitHub Actions (`.github/workflows/pixel-radar.yml`). Start it by hand under **Actions → Pixel radar → Run workflow**.
- Keeps its data in `pixel.json`, apart from the S26 files. Refurbished phones, the XL and the Fold are left out.
- To change the target price, edit `"target"` in `pixel.json`. At or under it, a GitHub issue is opened, which sends you a notification.
- To add or remove a shop, edit `SOURCES` in the script. Tests: `python3 -m unittest scripts/test_pixel_radar.py`.
