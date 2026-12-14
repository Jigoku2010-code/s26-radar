# S26 Radar

Deal tracker for the Samsung Galaxy S26 Ultra (512GB and 1TB) in the Netherlands, Italy, Germany, Belgium and Luxembourg.

- `index.html` is the app page. It loads `deals.json` every time it opens.
- `deals.json` holds the prices, promotions, alerts and price history. A scheduled Claude task updates it about every 2 hours.

Open it at https://jigoku2010-code.github.io/s26-radar/ once GitHub Pages is on.

## Code hunter

`scripts/code_hunter.py` looks for Samsung promo codes posted publicly on Dutch and Italian sites (Samsung newsrooms and offer pages, Pepper NL, Android Planet, Androidworld, TuttoAndroid, Smartworld, TecnoAndroid, HDblog, SamMobile and Google News). Swiss posts are skipped.

- Runs every 3 hours on GitHub Actions (`.github/workflows/code-hunter.yml`), so requests come from GitHub, not from your own connection. You can also start it by hand under **Actions → Code hunter → Run workflow**.
- Writes what it finds to `codes.json`, shown under **Codes spotted** on the Promos tab. Each new code also opens a GitHub issue, which sends you a GitHub notification.
- Plays by the rules: follows robots.txt, identifies itself, makes one request per source per run with pauses in between, backs off for 24 h when a site refuses, never logs in and never tries codes at checkout.
- To add or remove a source, edit the `SOURCES` list at the top of the script. Tests: `python3 -m unittest scripts/test_code_hunter.py`.
