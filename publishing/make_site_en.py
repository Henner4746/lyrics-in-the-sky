"""Builds the English page docs/en/index.html and docs/sitemap.xml from docs/index.html.

The website has one source, docs/index.html (German at /). Search engines need one address per language, so
/en/ is the same page with English as its language and English search texts. Run after every change:

    py -3 publishing/make_site_en.py
"""
import datetime
import pathlib

SITE = "https://henner4746.github.io/lyrics-in-the-sky/"
DOCS = pathlib.Path(__file__).resolve().parent.parent / "docs"

EN_SEO = f"""<!-- seo -->
<title>Lyrics in the Sky – Minecraft mod: song lyrics word by word in the sky</title>
<meta name="description" content="Free Fabric mod for Minecraft 26.2 and 26.3: the song playing on your PC – Spotify, Amazon Music, YouTube Music – appears word by word in the sky, around you or as subtitles. Open source, no login needed.">
<link rel="canonical" href="{SITE}en/">
<meta property="og:locale" content="en_US">
<meta property="og:locale:alternate" content="de_DE">
<meta property="og:url" content="{SITE}en/">
<meta property="og:title" content="Lyrics in the Sky – song lyrics in the Minecraft sky">
<meta property="og:description" content="The song you are listening to, sung across the Minecraft sky, word by word. Free Fabric mod for Minecraft 26.2 and 26.3.">
<script type="application/ld+json">
{{"@context": "https://schema.org", "@type": "SoftwareApplication", "name": "Lyrics in the Sky",
 "description": "Free Fabric mod for Minecraft Java 26.2 and 26.3 that shows the lyrics of the song you are playing word by word in the sky, around the player or on the screen.",
 "url": "{SITE}en/", "inLanguage": "en", "applicationCategory": "GameApplication", "applicationSubCategory": "Minecraft mod",
 "operatingSystem": "Windows, Linux, macOS", "softwareRequirements": "Minecraft Java Edition 26.2 or 26.3, Fabric Loader, Fabric API, Java 25",
 "downloadUrl": "https://github.com/Henner4746/lyrics-in-the-sky/releases/latest", "image": "{SITE}img/og.png",
 "license": "https://opensource.org/licenses/MIT", "isAccessibleForFree": true,
 "offers": {{"@type": "Offer", "price": "0", "priceCurrency": "EUR"}},
 "author": {{"@type": "Person", "name": "Henner4746", "url": "https://github.com/Henner4746"}},
 "sameAs": ["https://github.com/Henner4746/lyrics-in-the-sky", "https://www.curseforge.com/minecraft/mc-mods/lyrics-in-the-sky", "https://discord.gg/SkXGJ983ez"]}}
</script>
<!-- /seo -->"""


def build_en(html: str) -> str:
    start, end = html.index("<!-- seo -->"), html.index("<!-- /seo -->") + len("<!-- /seo -->")
    html = html[:start] + EN_SEO + html[end:]
    html = html.replace('<html lang="de" data-lang="de">', '<html lang="en" data-lang="en">', 1)
    # Everything on the page is linked relative to the site root.
    html = html.replace('<meta charset="utf-8">', '<meta charset="utf-8">\n<base href="../">', 1)
    html = html.replace('data-set-lang="de" aria-pressed="true"', 'data-set-lang="de" aria-pressed="false"', 1)
    html = html.replace('data-set-lang="en" aria-pressed="false"', 'data-set-lang="en" aria-pressed="true"', 1)
    for needle in ('<html lang="en" data-lang="en">', '<base href="../">', "<!-- seo -->"):
        assert needle in html, needle
    return html


def sitemap() -> str:
    today = datetime.date.today().isoformat()
    links = "".join(
        f'\n    <xhtml:link rel="alternate" hreflang="{code}" href="{SITE}{path}"/>'
        for code, path in (("de", ""), ("en", "en/"), ("x-default", ""))
    )
    urls = "".join(f"\n  <url>\n    <loc>{SITE}{path}</loc>\n    <lastmod>{today}</lastmod>{links}\n  </url>" for path in ("", "en/"))
    return ('<?xml version="1.0" encoding="UTF-8"?>\n'
            '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9" xmlns:xhtml="http://www.w3.org/1999/xhtml">'
            f"{urls}\n</urlset>\n")


if __name__ == "__main__":
    source = (DOCS / "index.html").read_text(encoding="utf-8")
    (DOCS / "en").mkdir(exist_ok=True)
    (DOCS / "en" / "index.html").write_text(build_en(source), encoding="utf-8", newline="\n")
    (DOCS / "sitemap.xml").write_text(sitemap(), encoding="utf-8", newline="\n")
    print("docs/en/index.html and docs/sitemap.xml written")
