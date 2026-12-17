"""Generates the document-intake test fixtures (run once; outputs are committed)."""
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas
from docx import Document
from openpyxl import Workbook
from pptx import Presentation
from pptx.util import Inches
from pypdf import PdfReader, PdfWriter
from PIL import Image, ImageDraw, ImageFont
import io

FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"

# Two text pages and one scanned (image-only) page.
img = Image.new("L", (1700, 400), 255)
ImageDraw.Draw(img).text((40, 120), "SCANNED REQUIREMENT REQ-9 The system shall archive invoices", fill=0,
                         font=ImageFont.truetype(FONT, 48))
img.save("scan.png")
c = canvas.Canvas("requirements.pdf", pagesize=A4)
c.drawString(72, 750, "REQ-1 The system shall let customers register.")
c.drawString(72, 730, "REQ-2 The system shall send a confirmation e-mail.")
c.showPage()
c.drawString(72, 750, "REQ-3 Orders are stored for seven years.")
c.showPage()
c.drawImage("scan.png", 30, 500, width=540, height=127)
c.showPage()
c.save()

w = PdfWriter()
for p in PdfReader("requirements.pdf").pages:
    w.add_page(p)
w.encrypt("secret")
with open("encrypted.pdf", "wb") as f:
    w.write(f)

with open("corrupt.pdf", "wb") as f:
    f.write(b"%PDF-1.7\n" + bytes(range(256)) * 20)

d = Document()
d.add_heading("Payment requirements", 1)
d.add_paragraph("REQ-10 Payments are authorised within 3 seconds.")
t = d.add_table(rows=2, cols=2)
t.cell(0, 0).text = "ID"; t.cell(0, 1).text = "Priority"
t.cell(1, 0).text = "REQ-10"; t.cell(1, 1).text = "Must"
d.save("payments.docx")

wb = Workbook()
ws = wb.active; ws.title = "Functional"
ws.append(["ID", "Text"]); ws.append(["REQ-20", "Export orders to CSV"])
ws2 = wb.create_sheet("NonFunctional"); ws2.append(["ID", "Text"]); ws2.append(["NFR-1", "Pages load in 2 s"])
wb.save("backlog.xlsx")

prs = Presentation()
for title in ["Vision: self-service portal", "Scope: web and mobile"]:
    s = prs.slides.add_slide(prs.slide_layouts[1]); s.shapes.title.text = title
prs.save("vision.pptx")

with open("notes.md", "w") as f:
    f.write("# Notes\n\nREQ-30 Users can reset passwords.\n")
