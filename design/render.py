"""Render the LabPulse concept UI screens (design/screens.html) to PNG images.

Run by the 'Render UI screens' GitHub Action; output goes to design/screens/.
"""
import pathlib
from playwright.sync_api import sync_playwright

root = pathlib.Path(__file__).resolve().parent
src = (root / "screens.html").as_uri()
out = root / "screens"
out.mkdir(exist_ok=True)

with sync_playwright() as p:
    browser = p.chromium.launch()
    page = browser.new_page(viewport={"width": 2260, "height": 1900}, device_scale_factor=2)
    page.goto(src)
    page.wait_for_timeout(800)
    for i in range(1, 11):
        page.locator(f"#s{i:02d}").screenshot(path=str(out / f"screen-{i:02d}.png"))
    page.close()

    page = browser.new_page(viewport={"width": 2260, "height": 1900}, device_scale_factor=1)
    page.goto(src)
    page.wait_for_timeout(800)
    page.locator("#grid").screenshot(path=str(out / "overview.png"))
    browser.close()

print("Rendered", len(list(out.glob("*.png"))), "images to", out)
