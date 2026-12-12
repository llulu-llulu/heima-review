"""Build a clean, allowlisted demo site without copying account pages or uploads."""
import json
import re
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parents[1] / "nginx-1.18.0/html/hmdp"
PAGES = ("index", "ai", "blog-detail", "shop-list", "shop-detail")
SOURCE_FILES = {
    "css": (*PAGES, "shop-guide", "public-demo"),
    "js": ("ai", "blog-detail", "cover-fx", "discover", "filament", "public-demo",
           "shop-detail", "shop-guide", "shop-list", "vue"),
}
MARKER = """<head>
  <meta name="hmdp-mode" content="public-demo">
  <link rel="stylesheet" href="css/public-demo.css">
  <script src="js/public-demo.js" defer></script>"""


def bundle(dest):
    dest.mkdir(parents=True, exist_ok=False)
    for name in PAGES:
        file = name + ".html"
        page = (SOURCE / file).read_text(encoding="utf-8")
        if page.count("<head>") != 1:
            raise ValueError(f"Missing head in {file}")
        page = page.replace("<head>", MARKER).replace("imgs/blogs/blog1.jpg", "imgs/blogs/riding.svg")
        (dest / file).write_text(page, encoding="utf-8")

    for ext, names in SOURCE_FILES.items():
        (dest / ext).mkdir()
        for name in names:
            source = SOURCE / ext / (name + "." + ext)
            shutil.copyfile(source, dest / ext / source.name)

    catalog = json.loads((HERE / "catalog.json").read_text(encoding="utf-8"))
    (dest / "imgs/icons").mkdir(parents=True)
    shutil.copyfile(SOURCE / "imgs/icons/default-icon.png", dest / "imgs/icons/default-icon.png")
    for row in catalog["shops"] + catalog["blogs"]:
        for image in filter(None, row["images"].split(",")):
            if image == "/imgs/blogs/riding.svg":
                source = HERE / "riding.svg"
            elif re.fullmatch(r"/imgs/blogs/[0-9]+/[0-9]+/[a-f0-9-]+\.jpg", image):
                source = SOURCE / image[1:]
            else:
                raise ValueError("Only curated local images can be published")
            target = dest / image[1:]
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target)


if __name__ == "__main__":
    bundle(Path(sys.argv[1]))
