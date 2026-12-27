"""Original diagrams and multilingual worksheets for the fictional Hailan pilot."""
from pathlib import Path
from functools import lru_cache
from io import BytesIO
import os
import math
from PIL import Image, ImageDraw, ImageFont
from docx import Document
from docx.shared import Pt
from docx.oxml.ns import qn

INK="#152842"
TEXT="#344960"
SLATE="#5C7189"
BLUE="#254FCA"
MINT="#22B9AF"
S=2
CJK=Path(os.environ.get("WINDIR","C:/Windows"))/"Fonts"


@lru_cache(maxsize=128)
def face(size,bold=False,lang="zh",mono=False):
    font=("consolab.ttf" if bold else "consola.ttf") if mono else {
        "zh":"msyhbd.ttc" if bold else "msyh.ttc",
        "en":"segoeuib.ttf" if bold else "segoeui.ttf",
        "ja":"YuGothB.ttc" if bold else "YuGothM.ttc"
    }[lang]
    choices=[CJK/font]
    if not mono:
        if os.environ.get("XULAN_FONT"): choices.append(Path(os.environ["XULAN_FONT"]))
        choices.append(Path("/usr/share/fonts/opentype/noto/NotoSansCJK-"+("Bold" if bold else "Regular")+".ttc"))
    choices.append(Path("/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf"))
    path=next((p for p in choices if p.exists()),None)
    if not path: raise RuntimeError("请在 XULAN_FONT 指定支持中、英、日文的字体路径")
    return ImageFont.truetype(str(path),int(size*S))


class Sheet:
    def __init__(self,w,h,color="#FFFFFF"):
        self.image=Image.new("RGB",(w*S,h*S),color)
        self.draw=ImageDraw.Draw(self.image)

    def line(self,points,fill,width=1):
        self.draw.line([(round(x*S),round(y*S)) for x,y in points],fill=fill,width=int(width*S),joint="curve")

    def block(self,x,y,w,h,fill,radius=0,outline=None):
        self.draw.rounded_rectangle((x*S,y*S,(x+w)*S,(y+h)*S),radius=radius*S,fill=fill,outline=outline,width=S)

    def polygon(self,points,color,edge=None):
        self.draw.polygon([(round(x*S),round(y*S)) for x,y in points],fill=color,outline=edge,width=S)

    def oval(self,x,y,rx,ry,color,edge=None,width=1):
        self.draw.ellipse(((x-rx)*S,(y-ry)*S,(x+rx)*S,(y+ry)*S),fill=color,outline=edge,width=round(width*S))

    def text(self,x,y,text,size=18,color=INK,bold=False,lang="zh",mono=False,anchor="lt",limit=None):
        font=face(size,bold,lang,mono)
        while limit and self.draw.textlength(text,font=font)>limit*S and size>9:
            size-=.5
            font=face(size,bold,lang,mono)
        self.draw.text((x*S,y*S),text,fill=color,font=font,anchor=anchor)

    def output(self):
        out=BytesIO()
        self.image.save(out,"PNG",compress_level=7)
        return out.getvalue()


def apparatus(sheet,offset=0):
    """An axonometric housing, mounting holes, trigger ports and a coated lens."""
    s=sheet
    def p(x,y):return (x+offset,y)
    def poly(points,color,edge=None):s.polygon([p(x,y) for x,y in points],color,edge)
    def line(points,color,width=1):s.line([p(x,y) for x,y in points],color,width)
    def oval(x,y,w,h,color,edge=None,size=1):s.oval(*p(x,y),w,h,color,edge,size)
    poly([(141,306),(266,339),(433,291),(315,268)],"#D6DFEE")
    poly([(210,180),(314,200),(440,165),(334,145)],"#FDFCFC","#7288A5")
    poly([(314,200),(440,165),(440,279),(314,315)],"#9DB3CA","#617996")
    poly([(210,180),(314,200),(314,315),(210,292)],"#D7E5F3","#7288A5")
    poly([(219,186),(305,203),(305,305),(219,288)],"#2E4767","#172D4B")
    for i in range(7):
        x=224+i*12
        line([(x,180+(i*2.3)),(x+114,149+(i*2.3))],"#BECFDE",1.7)
    for i in range(6):
        line([(326,211+i*4.3),(428,182+i*4.3)],"#5C7694",1.6)
        line([(326,212+i*4.3),(428,183+i*4.3)],"#D3E1F0",1)
    poly([(322,248),(432,216),(432,246),(322,278)],INK)
    poly([(322,248),(333,245),(333,275),(322,278)],MINT)
    for i in range(3):
        x=341+i*6
        line([(x,256-i*1.7),(x+4,251-i*1.7),(x+8,254-i*1.7)],"#B0DDFF",1.6)
    line([(369,246),(419,231)],"#D4EEFF",2.2)
    line([(369,252),(400,243)],"#6188AD",1.3)
    for x,y in [(225,194),(298,208),(225,282),(298,297),(325,294),(425,266)]:
        oval(x,y,3.7,4.3,"#B5CADA","#456581")
        line([(x-1.8,y+1.2),(x+1.8,y-1.2)],INK,.9)
    for x,y in [(256,171),(309,182),(344,153),(391,163)]:
        oval(x,y,7,2.5,"#496481","#AEC5D5")
        oval(x,y+.5,4.8,1.5,INK)
    for x,y,rx,ry,color in [(259,245,40,48,"#14243C"),(255,246,40,48,"#617B96"),
        (251,247,40,48,INK),(244,249,41,48,"#4B6684"),(236,251,41,48,"#152B49"),
        (230,253,42,49,"#354D67"),(224,254,42,49,"#6B85A0"),(220,255,42,49,"#162944"),
        (207,259,42,49,INK),(204,260,42,49,"#91A7BC"),(201,260,42,49,"#263E58"),
        (193,262,42,49,"#182944"),(190,263,42,49,"#0D1F37")]:
        oval(x,y,rx,ry,color,"#132A43")
    for rad in [i*.11 for i in range(-14,13)]:
        line([(195+42*math.cos(rad),261+48*math.sin(rad)),(217+42*math.cos(rad),255+48*math.sin(rad))],"#405878",.9)
    for rx,ry,color,edge in [(42,49,INK,"#6C8598"),(38,45,"#0D2033","#385872"),(33,40,"#243B58","#0A1B31"),
                             (29,35,"#112F46","#587897"),(23,29,"#123939","#0B1420"),(19,24,"#101D36","#2F5668")]:
        oval(190,263,rx,ry,color,edge,1.4)
    oval(184,258,6,7,"#215271");oval(181,253,2,3,"#88DDD0")
    oval(200,274,3.4,4,"#304975")
    for x,y,dx,dy,label in [(171,237,96,200,"01"),(369,198,468,155,"02"),(333,292,454,318,"03")]:
        line([(x,y),(dx,dy)],BLUE,1.1)
        oval(x,y,2.5,2.5,"#FFFFFF",BLUE)
        oval(dx,dy,11,11,"#FFFFFF",BLUE,1.1)
        s.text(dx+offset,dy,label,10,BLUE,True,"en",True,"mm")


COPY={
 "zh":("C200 工业相机调试手册","售后技术组  /  现场作业速查","核对设备与版本","先核对铭牌上的型号，再选择相应配置。连接相机前，确认工单与设备编号一致。",
      "检查画面与触发","用测试卡确认取景范围与清晰度，记录连续三帧画面。保存一份未裁切的原图。",
      "归档现场记录","在服务工单中填写设备序列号、配置版本与检查结果。异常项请附原图和复现说明。",
      "试点示例 · 仅用于演练，实际作业以获批现场规程为准。"),
 "en":("C200 camera setup guide","FIELD SERVICE  /  QUICK REFERENCE","Verify the model","Read the model label and select its configuration. Match the serial number to the service ticket before connecting.",
      "Check image and trigger","Use the test chart to check framing and focus. Capture three consecutive frames and keep an uncropped original.",
      "File the service record","Record the serial number, configuration and results. Attach an original frame and reproduction notes for any issue.",
      "Pilot exercise only. Follow the approved site procedure for actual work."),
 "ja":("C200 産業用カメラ調整手順書","サービス技術部  /  現場用ガイド","機種と版の確認","銘板の機種を確認し、対応する設定を選びます。接続前に製造番号と作業票を照合してください。",
      "画像とトリガーの確認","テストチャートで画角とピントを確認します。連続した 3 フレームを記録し、元画像を保存します。",
      "作業記録の保存","製造番号、設定の版、点検結果を作業票に記録します。異常がある場合は元画像と再現手順を添付します。",
      "訓練用資料です。実際の作業では承認された現場手順に従ってください。")
}


def paragraph(s,x,y,text,lang,width,size=15):
    sep=" " if lang=="en" else ""
    words=text.split() if sep else list(text)
    line=""
    for word in words:
        new=line+sep+word if line else word
        if s.draw.textlength(new,font=face(size,False,lang))>width*S:
            s.text(x,y,line,size,TEXT,lang=lang)
            y+=size+7
            line=word
        else:line=new
    if line:s.text(x,y,line,size,TEXT,lang=lang)


def manual(lang,version):
    copy=list(COPY[lang])
    if version==3:
        copy[5]={"zh":"使用 B 型触发配置，连续采集三帧。先检查画面清晰度，再核对触发计数。保留未裁切的原图。",
            "en":"Select the B trigger profile. Capture three frames. Check focus first, then verify the trigger count. Keep the original.",
            "ja":"B 型の設定で連続 3 フレームを取得します。ピントとトリガー回数を順に確認し、元画像を保存します。"}[lang]
    s=Sheet(600,850)
    s.block(0,0,600,9,BLUE)
    s.text(36,31,"HAILAN   /   FIELD NOTES",13,BLUE,True,"en",True)
    s.text(564,31,f"A-017   /   V{version}   /   {lang.upper()}",13,SLATE,True,"en",True,"rt")
    s.text(35,65,copy[0],31,INK,True,lang,limit=525)
    s.text(37,111,copy[1],12,SLATE,False,lang)
    s.block(36,141,528,203,"#EDF3FB",10)
    for x in range(55,560,16):
        for y in range(155,339,16):s.oval(x,y,.65,.65,"#C3D4EA")
    apparatus(s,14)
    s.text(50,321,"FIG. 01",10,SLATE,True,"en",True)
    s.text(548,321,"C200-B" if version==3 else "C200-A   /   C200-B",10,BLUE,True,"en",True,"rt")
    for i in range(3):
        y=376+i*116
        s.block(36,y,39,36,"#EFF4FF",6)
        s.text(55.5,y+18,f"0{i+1}",16,BLUE,True,"en",True,"mm")
        s.text(92,y+1,copy[2+i*2],18,INK,True,lang)
        paragraph(s,92,y+33,copy[3+i*2],lang,462,15.5)
        if i!=2:s.line([(92,y+96),(564,y+96)],"#E1E7F0",1)
    s.block(36,727,528,45,"#E8F6F3",5)
    s.block(36,727,4,45,"#1A9686",1)
    s.text(52,742,copy[8],12.5,"#156356",True,lang,limit=490)
    s.line([(36,794),(564,794)],"#DCE4F0")
    s.text(36,809,"HAILAN   /   SERVICE ENGINEERING",10.5,SLATE,True,"en",True)
    s.text(564,809,"01   /   01",10.5,SLATE,True,"en",True,"rt")
    return s.output()


def worksheet(code,title,topic,steps,index):
    s=Sheet(600,760)
    color=["#2359BE","#007969","#B35924","#473DB4","#196881"][index%5]
    s.block(0,0,600,193,INK)
    s.block(0,0,8,193,color)
    s.text(38,29,"HAILAN   /   OPERATIONS",12,"#94D3D2",True,"en",True)
    s.text(563,29,code,13,"#D7E1F3",True,"en",True,"rt")
    s.text(36,82,title,29,"#FFFFFF",True,limit=530)
    s.text(38,140,topic,14,"#D5E1EB")
    for i,(heading,copy) in enumerate(steps):
        y=230+135*i
        s.text(38,y,"0"+str(i+1),24,color,True,"en",True)
        s.text(97,y,heading,19,INK,True)
        paragraph(s,97,y+37,copy,"zh",460,16)
        s.line([(38,y+109),(562,y+109)],"#D7DFE9")
    s.text(38,657,"现场确认",14,color,True)
    for i,text in enumerate(["设备编号已复核","记录清晰可追溯","工单已更新"]):
        x=40+i*183
        s.block(x,694,14,14,"#FFFFFF",3,"#8A9CB0")
        s.text(x+23,694,text,13,TEXT)
    s.text(38,734,"海岚设备  /  模拟工作资料，仅供内部试点演练",10.5,SLATE)
    return s.output()


def source_doc(title,version,steps=None):
    doc=Document()
    doc.styles["Normal"].font.name="Microsoft YaHei"
    doc.styles["Normal"].font.size=Pt(11)
    doc.styles["Normal"].element.rPr.rFonts.set(qn("w:eastAsia"),"微软雅黑")
    doc.core_properties.author="海岚设备 · 技术资料组"
    doc.core_properties.title=title
    doc.add_heading(title,0)
    doc.add_paragraph(f"工作源稿    /    V{version}    /    海岚设备 · 技术资料组")
    if steps is None:
        c=COPY['zh']
        steps=[(c[2+2*i],c[3+2*i]) for i in range(3)]
        if version==3: steps[1]=(steps[1][0],"使用 B 型触发配置，连续采集三帧。先检查画面清晰度，再核对触发计数。保留未裁切的原图。")
        doc.add_paragraph("适用机型    "+("C200 B 型" if version==3 else "C200 A 型与 B 型"))
    for i,(head,text) in enumerate(steps):
        doc.add_heading(f"{i+1}. {head}",1)
        doc.add_paragraph(text)
    doc.add_paragraph("仅供试点演练。请通过收件箱核对正式阅读件和适用设备。")
    out=BytesIO()
    doc.save(out)
    return out.getvalue()
