"""Rebuild the public site's small font from the distributed PSQ typeface."""

from pathlib import Path

from fontTools import subset
from fontTools.ttLib import TTFont

root = Path(__file__).resolve().parents[1]
fonts = root / "public" / "fonts"
sources = ["LandingPage.tsx", "SiteVisuals.tsx", "IOSInstallGuide.tsx"]
text = "".join((root / "src" / name).read_text(encoding="utf-8") for name in sources)
options = subset.Options()
options.layout_features = ["*"]
options.name_IDs = ["*"]
options.name_languages = ["*"]
with TTFont(fonts / "psq-hybrid.woff2", recalcTimestamp=False) as font:
    glyphs = subset.Subsetter(options=options)
    glyphs.populate(unicodes=set(range(0x100)) | set(map(ord, text)))
    glyphs.subset(font)
    font.save(fonts / "psq-landing.woff2")
