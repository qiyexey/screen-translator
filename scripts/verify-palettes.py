"""Check contrast for the app's Material color pairs and home gradients."""
from pathlib import Path
import xml.etree.ElementTree as ET

RES = Path(__file__).resolve().parents[1] / "app/src/main/res"


def luminance(rgb):
    channels = [v / 255 for v in bytes.fromhex(rgb.removeprefix("#"))]
    linear = [c / 12.92 if c <= .04045 else ((c + .055) / 1.055) ** 2.4 for c in channels]
    return sum(c * w for c, w in zip(linear, (.2126, .7152, .0722)))


def check(label, background, foreground):
    dark, light = sorted((luminance(background), luminance(foreground)))
    ratio = (light + .05) / (dark + .05)
    if ratio < 4.5:
        raise ValueError(f"{label} {background} / {foreground}: {ratio:.2f}")


def items(style):
    return {item.attrib["name"]: item.text for item in style.findall("item")}


heroes = {s.attrib["name"]: items(s)
          for s in ET.parse(RES / "values/hero_colors.xml").findall("style")}
scenes = [hero["heroScene"] for hero in heroes.values()]
if len(set(scenes)) != len(heroes):
    raise ValueError("Each palette needs a distinct header illustration")
for scene in scenes:
    if not scene.startswith("@drawable/") or not (RES / (scene[1:] + ".xml")).is_file():
        raise ValueError(f"Missing header illustration: {scene}")
for name, hero in heroes.items():
    for stop in ("heroStart", "heroMiddle", "heroEnd"):
        check(name, hero[stop], hero["heroAccent"])

for mode in ("values", "values-night"):
    folder = RES / mode
    colors = {"@color/" + c.attrib["name"]: c.text
              for c in ET.parse(folder / "colors.xml").findall("color")}
    base = ET.parse(folder / "themes.xml").find("style[@name='Theme.ScreenTranslator']")
    defaults = {key: colors.get(value, value) for key, value in items(base).items()}
    palettes = ET.parse(folder / "palettes.xml").findall("style")
    if {s.attrib["parent"] for s in palettes} != set(heroes):
        raise ValueError(f"Missing palette in {mode}")
    for style in palettes:
        label = mode + "/" + style.attrib["name"]
        theme = defaults | items(style)
        for role in ("Primary", "PrimaryContainer", "Secondary", "SecondaryContainer",
                     "Surface", "SurfaceVariant"):
            check(label, theme["color" + role], theme["colorOn" + role])
        check(label, theme["colorSurface"], theme["colorPrimary"])
    print(f"{mode}: {len(palettes)} palettes passed")
