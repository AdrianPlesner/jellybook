#!/usr/bin/env python3
"""Writes small sample ebooks and comics for trying out the reader against the dev server.

Generates, with nothing but the standard library:
  - an EPUB 3 with several chapters, a nested table of contents, footnote links and a picture
  - a multi-page text PDF
  - a CBZ comic whose pages have panels in a few common layouts, for the panel-by-panel view

A CBR needs the proprietary `rar` tool to create, so none is generated; a CBZ renamed to .cbr is written instead, which
the reader must recognise by its contents.

Usage: tools/make-sample-ebooks.py <output-dir>
"""
import os
import struct
import sys
import zlib
import zipfile

LOREM = (
    "The lantern swung on its hook as the boat rounded the point, and for a moment the whole harbour lay open below them: "
    "the long wall, the sleeping fishing boats, the one lit window above the chandler's shop. Nobody spoke. The oars "
    "dipped and rose and the water ran off them in threads of light. "
)


def epub(path):
    chapters = []
    for number in range(1, 7):
        paragraphs = "".join(
            f"<p>{LOREM * 3}</p>" for _ in range(6 + number)
        )
        note = f'<p>A note is waiting at the end<a id="ref{number}" href="notes.xhtml#n{number}"><sup>{number}</sup></a>.</p>'
        picture = '<p class="centre"><img src="../images/harbour.png" alt="The harbour"/></p>' if number == 2 else ""
        chapters.append((
            f"chapter{number}.xhtml",
            f"Chapter {number}",
            f"<h1>Chapter {number}</h1><h2 id=\"middle\">The {['Arrival','Harbour','Watch','Storm','Calm','Return'][number - 1]}</h2>"
            f"{picture}{paragraphs}{note}",
        ))
    notes = "".join(f'<p id="n{n}">{n}. Footnote {n}. <a href="chapter{n}.xhtml#ref{n}">Back</a></p>' for n in range(1, 7))

    def page(title, body):
        return (
            '<?xml version="1.0" encoding="utf-8"?>\n<!DOCTYPE html>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">'
            f'<head><title>{title}</title><link rel="stylesheet" type="text/css" href="../styles/book.css"/></head>'
            f"<body>{body}</body></html>"
        )

    manifest = "".join(
        f'<item id="c{i}" href="text/{name}" media-type="application/xhtml+xml"/>' for i, (name, _, _) in enumerate(chapters)
    )
    spine = "".join(f'<itemref idref="c{i}"/>' for i in range(len(chapters)))
    nav_items = "".join(
        f'<li><a href="{name}">{title}</a>' + ('<ol><li><a href="chapter2.xhtml#middle">The Harbour</a></li></ol>' if i == 1 else "") + "</li>"
        for i, (name, title, _) in enumerate(chapters)
    )
    with zipfile.ZipFile(path, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr(
            "META-INF/container.xml",
            '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>',
        )
        z.writestr(
            "OEBPS/content.opf",
            '<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">'
            '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">jellybook-sample-epub</dc:identifier>'
            '<dc:title>The Harbour at Night</dc:title><dc:creator>Sample Writer</dc:creator><dc:language>en</dc:language></metadata>'
            '<manifest><item id="nav" href="text/nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
            '<item id="css" href="styles/book.css" media-type="text/css"/>'
            '<item id="img" href="images/harbour.png" media-type="image/png"/>'
            '<item id="notes" href="text/notes.xhtml" media-type="application/xhtml+xml"/>'
            f"{manifest}</manifest><spine>{spine}<itemref idref=\"notes\"/></spine></package>",
        )
        z.writestr(
            "OEBPS/styles/book.css",
            "body { background: white; color: black; font-family: Georgia, serif; font-size: 12pt; }\n"
            "h1 { font-size: 2em; text-align: center; color: #222; }\n"
            "p { text-indent: 1.5em; margin: 0; font-size: 12pt; }\n"
            ".centre { text-align: center; text-indent: 0; }\n",
        )
        z.writestr("OEBPS/images/harbour.png", png_scene(480, 300))
        z.writestr("OEBPS/text/nav.xhtml", page("Contents", f'<nav epub:type="toc"><h1>Contents</h1><ol>{nav_items}</ol></nav>'))
        for name, title, body in chapters:
            z.writestr(f"OEBPS/text/{name}", page(title, body))
        z.writestr("OEBPS/text/notes.xhtml", page("Notes", f"<h1>Notes</h1>{notes}"))


def pdf(path, pages=12):
    objects = []

    def add(body):
        objects.append(body)
        return len(objects)

    font = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>")
    bold = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>")
    page_ids = []
    pages_id_placeholder = len(objects) + 1 + pages * 2
    words = (LOREM * 40).split()
    for number in range(1, pages + 1):
        lines, line = [], ""
        for word in words[(number * 37) % 200:]:
            if len(line) + len(word) > 78:
                lines.append(line)
                line = ""
            line += word + " "
            if len(lines) >= 46:
                break
        text = [f"BT /F2 20 Tf 72 760 Td (Section {number}) Tj ET"]
        text.append("BT /F1 11 Tf 14 TL 72 730 Td")
        for entry in lines:
            text.append("(" + entry.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)") + ") '")
        text.append("ET")
        text.append(f"BT /F1 9 Tf 300 40 Td ({number}) Tj ET")
        stream = "\n".join(text).encode()
        content = add(b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream")
        page_ids.append(add(
            b"<< /Type /Page /Parent %d 0 R /MediaBox [0 0 612 792] /Contents %d 0 R "
            b"/Resources << /Font << /F1 %d 0 R /F2 %d 0 R >> >> >>" % (pages_id_placeholder, content, font, bold)
        ))
    kids = " ".join(f"{p} 0 R" for p in page_ids).encode()
    pages_id = add(b"<< /Type /Pages /Kids [" + kids + b"] /Count %d >>" % len(page_ids))
    assert pages_id == pages_id_placeholder
    catalog = add(b"<< /Type /Catalog /Pages %d 0 R >>" % pages_id)
    out = bytearray(b"%PDF-1.4\n")
    offsets = []
    for index, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += b"%d 0 obj\n" % index + body + b"\nendobj\n"
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objects) + 1)
    for offset in offsets:
        out += b"%010d 00000 n \n" % offset
    out += b"trailer\n<< /Size %d /Root %d 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, catalog, xref)
    with open(path, "wb") as f:
        f.write(out)


def png(width, height, pixel):
    """Encodes an RGB image; pixel(x, y) returns an (r, g, b) tuple."""
    raw = bytearray()
    for y in range(height):
        raw.append(0)
        for x in range(width):
            raw.extend(pixel(x, y))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(bytes(raw), 6))
        + chunk(b"IEND", b"")
    )


def png_scene(width, height):
    def pixel(x, y):
        if y > height * 0.65:
            return (30, 50, 90) if (x + y) % 9 else (200, 200, 120)
        return (240, 240, 250) if (x * 3 + y) % 17 else (180, 180, 200)
    return png(width, height, pixel)


# Panel layouts as (left, top, right, bottom) fractions of the page, in reading order.
LAYOUTS = [
    [(0.04, 0.03, 0.96, 0.32), (0.04, 0.34, 0.49, 0.65), (0.51, 0.34, 0.96, 0.65), (0.04, 0.67, 0.96, 0.97)],
    [(0.04, 0.03, 0.49, 0.48), (0.51, 0.03, 0.96, 0.48), (0.04, 0.50, 0.49, 0.97), (0.51, 0.50, 0.96, 0.97)],
    [(0.04, 0.03, 0.40, 0.97), (0.42, 0.03, 0.96, 0.49), (0.42, 0.51, 0.96, 0.97)],
    [(0.04, 0.03, 0.96, 0.97)],
    [(0.04, 0.03, 0.32, 0.31), (0.34, 0.03, 0.64, 0.31), (0.66, 0.03, 0.96, 0.31),
     (0.04, 0.33, 0.96, 0.64), (0.04, 0.66, 0.49, 0.97), (0.51, 0.66, 0.96, 0.97)],
]

COLOURS = [(196, 80, 60), (70, 120, 180), (90, 150, 90), (200, 160, 60), (140, 90, 160), (60, 150, 150)]


def comic_page(number, layout, width=600, height=900):
    boxes = [(int(l * width), int(t * height), int(r * width), int(b * height)) for l, t, r, b in layout]

    def pixel(x, y):
        for index, (l, t, r, b) in enumerate(boxes):
            if l <= x < r and t <= y < b:
                if x < l + 3 or x >= r - 3 or y < t + 3 or y >= b - 3:
                    return (15, 15, 15)
                # A big panel number drawn as a block, plus a shaded scene.
                cx, cy = (l + r) // 2, (t + b) // 2
                if abs(x - cx) < 18 and abs(y - cy) < 26 and (abs(x - cx) > 10 or abs(y - cy) > 18):
                    return (250, 250, 250)
                base = COLOURS[(index + number) % len(COLOURS)]
                shade = 0.75 + 0.25 * ((x + y) % 40) / 40
                return tuple(int(c * shade) for c in base)
        # Page number in the bottom margin.
        if height - 18 < y < height - 8 and width // 2 - 6 < x < width // 2 + 6:
            return (40, 40, 40)
        return (255, 255, 255)

    return png(width, height, pixel)


def cbz(path, pages=8):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("ComicInfo.xml", "<ComicInfo><Title>Panels</Title><Writer>Sample Artist</Writer></ComicInfo>")
        for number in range(1, pages + 1):
            z.writestr(f"Panels/page{number}.png", comic_page(number, LAYOUTS[(number - 1) % len(LAYOUTS)]))


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    out = sys.argv[1]
    os.makedirs(os.path.join(out, "The Harbour at Night"), exist_ok=True)
    os.makedirs(os.path.join(out, "Field Notes"), exist_ok=True)
    os.makedirs(os.path.join(out, "Panels"), exist_ok=True)
    os.makedirs(os.path.join(out, "Panels Renamed"), exist_ok=True)
    epub(os.path.join(out, "The Harbour at Night", "The Harbour at Night.epub"))
    pdf(os.path.join(out, "Field Notes", "Field Notes.pdf"))
    cbz(os.path.join(out, "Panels", "Panels.cbz"))
    cbz(os.path.join(out, "Panels Renamed", "Panels Renamed.cbr"), pages=3)
    print(f"sample ebooks written to {out}")


if __name__ == "__main__":
    main()
