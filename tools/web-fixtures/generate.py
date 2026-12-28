"""Generate fresh, local technical test inputs. No network, downloads, models or captured media."""
import argparse
import math
from pathlib import Path
import subprocess
from reportlab.lib.colors import HexColor
from reportlab.pdfgen.canvas import Canvas
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont

W,H,FPS=320,240,12
DARK="0b1727"
ACCENT="10ccab"

def frame(accent=ACCENT, shift=0):
    """Independent analytic coverage test at quarter/half sample points. No triangle mesh."""
    result=bytearray()
    base,ink=bytes.fromhex(DARK),bytes.fromhex(accent)
    for y in range(H):
        for x in range(W):
            inside=40<=x<280 and 40<=y<200 and (not 100<=y<140 or 80<=x<240)
            cut=abs(x+.25-160-shift)+abs(y+.5-120)<50
            result.extend(ink if inside and not cut else base)
    return result

def encode(path, frames, *options):
    cmd=["ffmpeg","-v","error","-nostdin","-y","-f","rawvideo","-pix_fmt","rgb24",
        "-s","320x240","-framerate",str(FPS),"-i","pipe:0","-map_metadata","-1","-an"]
    subprocess.run([*cmd,*options,str(path)],input=b"".join(frames),check=True)

def brief(path, second=False):
    for name in ("Sans-Regular","Sans-Bold","Mono-Bold"):
        pdfmetrics.registerFont(TTFont(name,"/usr/share/fonts/truetype/liberation/Liberation"+name+".ttf"))
    pdf=Canvas(str(path),pagesize=(612,792),invariant=1,initialFontName="Sans-Regular")
    pdf.setTitle("Aperture / Vulkan compute brief")
    pdf.setAuthor("Vulkan Studio test fixture")
    muted="43586e"
    def rect(x,y,w,h,color):
        pdf.setFillColor(HexColor("#"+color))
        pdf.rect(x,792-y-h,w,h,fill=1,stroke=0)
    def line(x,y,text,size=12,font="Sans-Regular",color=DARK):
        pdf.setFillColor(HexColor("#"+color))
        pdf.setFont(font,size)
        pdf.drawString(x,792-y,text)
    def deck(label,title):
        rect(0,0,612,11,ACCENT)
        line(42,54,"VULKAN  /  COMPUTE                                    "+label,11,"Mono-Bold",muted)
        line(42,108,title,35,"Sans-Bold")
    def footer(n):
        rect(42,734,528,1,"c7d3db")
        line(42,760,"VULKAN STUDIO     /     TECHNICAL REFERENCE",10,"Mono-Bold",muted)
        line(530,760,n,10,"Mono-Bold",muted)
        pdf.showPage()
    deck("APERTURE    01","A cutout in 16 triangles")
    line(42,139,"Triangulate a concave polygon with one hole. Write an RGBA image on the GPU.",13)
    rect(42,167,320,240,DARK)
    rect(82,207,240,160,ACCENT)
    for x in (82,282):
        rect(x,267,40,40,DARK)
    shape=pdf.beginPath()
    shape.moveTo(202,555)
    for x,y in [(252,505),(202,455),(152,505)]:
        shape.lineTo(x,y)
    shape.close()
    pdf.setFillColor(HexColor("#"+DARK))
    pdf.drawPath(shape,fill=1,stroke=0)
    line(385,191,"REFERENCE",11,"Mono-Bold",muted)
    line(385,220,"320 x 240 pixels",16,"Sans-Bold")
    for y,col,role in ((251,ACCENT,"FILL"),(305,DARK,"BACKGROUND")):
        rect(385,y,32,32,col)
        line(431,y+11,role,10,"Mono-Bold",muted)
        line(431,y+29,"#"+col.upper(),15,"Mono-Bold")
    line(385,378,"Origin at top left",11,"Sans-Regular",muted)
    line(385,394,"Positive Y points down",11,"Sans-Regular",muted)
    line(42,451,"Geometry",19,"Sans-Bold")
    for i,(key,value) in enumerate([("Boundary","From (40, 40) to (280, 200)."),
        ("Notches","Inset both sides 40 px for y = 100 to 140."),
        ("Diamond hole","Centre (160, 120). Each diagonal is 100 px."),
        ("Samples","Use (x + 0.25, y + 0.5) to avoid ties on the boundary.")]):
        y=482+i*29
        line(42,y,key,12,"Sans-Bold")
        line(179,y,value,12)
        rect(42,y+9,528,0.6,"dce4e9")
    line(42,618,"Readback checks",19,"Sans-Bold")
    line(42,648,"Run 8 x 8 workgroups. Synchronize shader writes before the host reads.",12)
    line(42,670,"The centre and both notches must show the background.",12)
    rect(42,689,528,30,"e4f8f4")
    line(54,709,"16 triangles      30,200 filled pixels      46,600 background pixels",11,"Mono-Bold")
    footer("01 / 02" if second else "01 / 01")
    if second:
        deck("APERTURE    02","Buffer handoff")
        line(42,157,"Verification marker     BARRIER-82",14,"Mono-Bold")
        line(42,196,"The compute stage writes pixel values into a host-visible storage buffer.")
        line(42,216,"Use a pipeline barrier before reading the result and wait for the queue to finish.")
        rect(42,252,528,103,DARK)
        line(60,281,"VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT",14,"Mono-Bold","e1fcff")
        line(60,307,"VK_ACCESS_SHADER_WRITE_BIT  ->  VK_ACCESS_HOST_READ_BIT",13,"Mono-Bold",ACCENT)
        line(60,333,"VK_PIPELINE_STAGE_HOST_BIT",14,"Mono-Bold","e1fcff")
        line(42,397,"Expected coverage",18,"Sans-Bold")
        line(42,432,"240 x 160  -  2 x 40 x 40  -  100 x 100 / 2  =  30,200",13,"Mono-Bold")
        line(42,482,"The hole removes 5,000 pixels. Dropping its inner ring must fail the coverage test.")
        footer("02 / 02")
    pdf.save()

def generate(root):
    root.mkdir(exist_ok=True,parents=True)
    reference=frame()
    assert reference.count(bytes.fromhex(ACCENT))==30200
    encode(root/"aperture.png",[reference],"-frames:v","1","-c:v","png","-threads","1")
    brief(root/"aperture.pdf")
    brief(root/"pages.pdf",True)
    def animation():
        for i in range(6*FPS):
            color=(ACCENT,"ffae46","b68aff")[i//(2*FPS)]
            yield frame(color,round(22*math.sin(i*math.pi/(FPS*2))))
    encode(root/"aperture.mp4",animation(),"-c:v","libx264","-threads","1","-pix_fmt","yuv420p",
        "-profile:v","baseline","-bf","0","-g","12","-crf","16","-movflags","+faststart")
    (root/"aperture.vtt").write_text("""WEBVTT

00:00:00.000 --> 00:00:02.000
Teal fill. The diamond moves right.

00:00:02.000 --> 00:00:04.000
Amber fill. The diamond moves left.

00:00:04.000 --> 00:00:06.000
Violet fill. The diamond moves right.
""",encoding="utf-8")

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory",type=Path)
    generate(parser.parse_args().directory)
