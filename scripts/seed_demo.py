"""Initialize only the local development enterprise. Uses the same commands as the UI.
No SQL, mass entitlement, plaintext credentials or fabricated receipts are imported.
"""
from __future__ import annotations
import json
from pathlib import Path
import datetime as dt
import sys
import uuid
import dev
import test_client
from test_client import Client
from scenario import Scenario, stamp
from pilot_art import manual, source_doc, worksheet, COPY

DEMO_STATE=dev.HOME/"pilot.json"
DOC="application/vnd.openxmlformats-officedocument.wordprocessingml.document"
EXTRAS=[
    ("A-011","M500 定期维护清单","MANUAL","MANUAL","M500-S","DRAFT","现场维护 · 例行复核",[
        ("查验工单","确认服务地点、工单编号、设备型号与最近一次维护日期。"),
        ("核对维护记录","对照上一周期记录，整理待核实项，记录本次维护的实际起止时间。"),
        ("补齐现场信息","标记需跟进的异常和负责人，交接完成后将记录归入该次服务工单。")]),
    ("A-012","现场服务交接规范","POLICY","STANDARD",None,"FROZEN","售后服务 · 值班交接",[
        ("核对交接范围","根据交接班记录，逐一核对设备、人员和未结工单。"),
        ("标记重点事项","列出尚未完成的现场反馈和承诺时间。需要复核的资料填写修订号。"),
        ("双方确认","由接班人员复述需要继续跟进的事项，记录交接时间与双方姓名。")]),
    ("A-014","C200 接口标识与位置图","IMAGE","MEDIA","C200-B","APPROVED","产品图册 · 设备识别",[
        ("成像镜头","对照图中 01 的位置，确认设备上的镜头编号。"),
        ("外壳与通风面","02 为外壳散热一侧。核对机身标签，选择适用型号的现场资料。"),
        ("固定座","03 为固定位置示意。外观有差异时，请先核对版本并向负责人反馈。")]),
    ("A-015","故障信息采集指引","MANUAL","TRAINING",None,"REVIEW","服务培训 · 信息采集",[
        ("记录现象","记录故障首次发生时间、实际表现、设备型号与服务工单编号。"),
        ("保留原始信息","保留原始日志和现场图片。对外提供任何资料前应先移除无关个人信息。"),
        ("交给技术负责人","按复现顺序整理附件，将无法复现的步骤单独列出。")]),
    ("A-016","维修工单附件命名规则","POLICY","STANDARD",None,"DRAFT","服务规范 · 资料整理",[
        ("保持可识别","使用工单编号、设备编号、附件用途和日期组成文件名。"),
        ("区分阅读件和源稿","文件名应写明用途。多语种资料使用独立的语种修订。"),
        ("检查归档结果","重新打开附件核对内容。若有误请建立新修订，保留原文件供追溯。")])
]


def upload(client,name,data,mime="image/png"):
    return client.post("/files",files={"file":(name,data,mime)})["id"]


class Pilot(Scenario):
    def __init__(self):
        if not (dev.our_pid("backend") and dev.healthy("backend")):
            raise RuntimeError("请先启动本机序澜开发服务")
        test_client.BASE=f"http://{dev.HOST}:{dev.PORTS['backend']}/api"
        super().__init__(dev.environment(False)["DEMO_PASSWORD"])
        self.editor=Client("editor",password=self.password)
        self.state=json.loads(DEMO_STATE.read_text("utf-8")) if DEMO_STATE.exists() else {}
        self.people=[self.owner,self.lead,self.translator,self.editor]
        self.start=self.state.get("start") or stamp(-2)
        if not self.state:
            if self.owner.get("/assets")["total"] or self.owner.get("/batches")["total"]:
                raise RuntimeError("检测到现有资产，未自动写入示例。可直接使用当前工作区。")
            self.record("start",self.start)

    def record(self,key,data):
        self.state[key]=data
        temporary=DEMO_STATE.with_suffix(".tmp")
        temporary.write_text(json.dumps(self.state,ensure_ascii=False,indent=2),"utf-8")
        temporary.replace(DEMO_STATE)
        return data

    def once(self,key,fn):
        return self.state[key] if key in self.state else self.record(key,fn())

    def products(self):
        """Explicit associations for the three generated models, never inferred from a user's codes."""
        if self.state.get("products.ready"):return
        admin=Client("admin",password=self.password)
        try:
            planned=[("C200","C200 工业相机",{"C200-A":"C200 A 型","C200-B":"C200 B 型"}),
                     ("M500","M500 系列",{"M500-S":"M500 标准型"})]
            known={p["code"]:p for p in admin.get("/dict/products")}
            devices={d["code"]:d for d in admin.get("/dict/devices")}
            for product,title,models in planned:
                if product in known:
                    row=known[product]
                    if not row["active"] or row["name"]!=title:continue
                    family=row["id"]
                else:
                    family=admin.post("/dict/products",{"code":product,"name":title,"active":True},
                                      key="pilot.product."+product)["id"]
                for model,name in models.items():
                    row=devices.get(model)
                    if not row or row["name"]!=name or not row["active"] or row["parentId"]:continue
                    url="/dict/devices/"+str(row["id"])
                    data={"name":name,"code":model,"active":True,"parentId":family,"reason":"归入试点样例产品系列"}
                    preview=admin.post(url+"/impact",data)
                    admin.post(url,dict(data,impactHash=preview["impactHash"]),key="pilot.model."+model)
            self.record("products.ready",True)
        finally:admin.post("/logout")

    def create(self,code,title,kind,category,tags,summary):
        data={"code":code,"title":title,"type":kind,"level":"INTERNAL",
            "categoryId":self.option("categories",category),"tags":tags,"summary":summary}
        return self.once(code,lambda:self.owner.post("/assets",data,key="pilot.asset."+code)["id"])

    def version(self,code,version,title,devices,summary,image,parent=None,steps=None):
        key=f"{code}.v{version}"
        source=self.once(key+".doc",lambda:upload(self.owner,f"{title}_V{version}_工作源稿.docx",source_doc(title,version,steps),DOC))
        reading=self.once(key+".png",lambda:upload(self.owner,f"{title}_V{version}_中文版.png",image))
        params={"language":"zh","deviceIds":[self.option("devices",d) for d in devices],"general":not devices,
               "sourceId":source,"readingId":reading,"startsAt":self.start,"parentId":parent,"changeNote":summary}
        return self.once(key,lambda:self.owner.post(f"/assets/{self.state[code]}/revisions",params,key="pilot.rev."+key)["id"])

    def review(self,rid,status):
        if status=="DRAFT":return
        self.once(f"freeze.{rid}",lambda:self.owner.post(f"/revisions/{rid}/freeze",{"version":1},key=f"pilot.freeze.{rid}"))
        if status=="FROZEN":return
        p=self.once(f"review.{rid}",lambda:self.submit_source(rid))
        if status=="APPROVED":self.once(f"approve.{p}",lambda:self.approve(p,reason="已核对机型、使用范围和阅读件。"))

    def language(self,rid,lang,version,approve=True):
        task=self.once(f"task.{rid}.{lang}",lambda:self.assign(rid,lang))
        filename=f"C200_Setup_Guide_V{version}.png" if lang=="en" else f"C200_調整手順書_V{version}.png"
        reading=self.once(f"file.{task}",lambda:upload(self.translator,filename,manual(lang,version)))
        p=self.once(f"translate.{task}",lambda:self.translator.post(f"/translations/{task}/submit",{
          "fileId":reading,"note":"请重点复核机型对应关系及触发步骤。","version":1},key=f"pilot.tr.{task}")["id"])
        if approve:self.once(f"approve.{p}",lambda:self.approve(p,reason="已对照源稿核准术语与操作顺序。"))

    def batch_preview(self,key,payload):
        bid=self.once(key,lambda:self.owner.post("/batches",payload,key="pilot.create."+key)["id"])
        self.once(key+".preview",lambda:self.owner.post(f"/batches/{bid}/preview",key="pilot.preview."+key))
        return self.batch(bid,wait=False)

    def extras(self):
        for ix,(code,title,kind,category,device,status,topic,steps) in enumerate(EXTRAS):
            aid=self.create(code,title,kind,category,[topic.split(" · ")[0],device or "通用"],topic)
            data=worksheet(code,title,topic,steps,ix)
            if code=="A-014":
                from pilot_art import Sheet,apparatus
                s=Sheet(600,680)
                s.block(0,0,600,8,"#0A8A82")
                s.text(36,29,"HAILAN   /   TECHNICAL DRAWING",13,"#0A8A82",True,"en",True)
                s.text(36,70,title,28,bold=True)
                s.block(36,126,528,235,"#EDF3FB",8)
                apparatus(s,12)
                for i,(head,txt) in enumerate(steps):
                    s.text(38,396+i*79,f"0{i+1}   {head}",16,bold=True)
                    s.text(38,427+i*79,txt,13,limit=520)
                s.text(38,643,"A-014   /   C200-B    ·    试点识别示意图",12)
                data=s.output()
            rid=self.version(code,1,title,[device] if device else [],"整理"+topic+"的现场核查流程。",data,steps=steps)
            if code=="A-011":
                self.once("share",lambda:self.owner.post(f"/assets/{aid}/shares",{"memberId":self.editor.user["id"],
                    "comment":True,"edit":True,"download":False},key="pilot.share.work"))
                self.once("comment",lambda:self.editor.post(f"/assets/{aid}/comments",{"revisionId":rid,"body":"请补上维护间隔和交接人签名栏，便于现场逐项核对。",
                    "location":"现场确认","required":False},key="pilot.comment.work"))
                self.once("required",lambda:self.owner.post(f"/assets/{aid}/comments",{"revisionId":rid,"body":"本轮冻结前补充双人交接确认，并核实维护间隔。",
                    "location":"现场确认","parentId":self.state["comment"]["id"],"required":True},key="pilot.required.work"))
            self.review(rid,status)
        folder=self.once("folder",lambda:self.owner.post("/folders",{"name":"现场作业资料"},key="pilot.work.folder")["id"])
        for code in ("A-011","A-012","A-015"):
            self.once("folder."+code,lambda:self.owner.post(f"/folders/{folder}/items",{"assetId":self.state[code]},key="pilot.folder."+code))

    def seed(self):
        self.products()
        self.extras()
        title=COPY["zh"][0]
        code="A-017"
        aid=self.create(code,title,"MANUAL","MANUAL",["工业相机","C200","现场调试"],"售后工程师现场核对机型、检查采集画面并归档结果时使用。按服务机型和工作语言提供阅读件。")
        both=("C200-A","C200-B")
        v1=self.version(code,1,title,both,"整理设备识别和现场确认的基础步骤。",manual("zh",1))
        self.review(v1,"FROZEN")
        v2=self.version(code,2,title,both,"补充 A、B 型设备的工单核对与原图留存要求。",manual("zh",2),v1)
        self.review(v2,"APPROVED")
        self.language(v2,"en",2)
        self.language(v2,"ja",2)
        original=self.batch_preview("baseline",self.rules(v2,both,title="C200 调试手册 · A / B 型首次发放"))
        p=self.once("baseline.review",lambda:self.submit_batch(original))
        self.once("baseline.launch",lambda:self.approve(p,reason="三种语言阅读件均已校对，按服务设备发放。"))
        base=self.batch(original["id"])
        if base["stats"]["delivered"]!=10:raise RuntimeError("试点发放未达到预期，已停止自动准备")
        for i in range(1,11):
            self.once(f"signed.{i}",lambda:self.read(base["id"],i))
        self.once("baseline.close",lambda:self.owner.post(f"/batches/{base['id']}/close",{"exception":False,"reason":"已逐项核对 10 份回执。"},key="pilot.baseline.close"))
        v3=self.version(code,3,title,("C200-B",),"仅更新 B 型触发配置，新增连续三帧检查与触发计数复核。A 型继续使用 V2。",manual("zh",3),v2)
        self.review(v3,"APPROVED")
        self.language(v3,"en",3)
        self.language(v3,"ja",3,False)
        b=self.batch_preview("pilot",self.rules(v3,title="C200 调试手册 · B 型换版",memberIds=[self.by_no["E001"]]))
        if [b["stats"][k] for k in ("candidates","original","ready","held","kept","excluded")]!=[12,9,7,2,1,2]:
            raise RuntimeError("试点名单发生变化，请核对预览。")
        for who in [*self.people,*self.members.values()]:
            for msg in who.get("/messages?size=100")["items"]:
                if msg["path"]!="/approvals/"+str(self.state["translate."+str(self.state[f"task.{v3}.ja"])]):
                    who.post(f"/messages/{msg['id']}/read")
        self.owner.get(f"/assets/{aid}")
        self.record("done",True)
        print(f"Pilot ready: {code}, {b['code']}, 12 candidates, 7 ready and 2 pending translation.")

    def logout(self):
        for who in [*self.people,*self.members.values()]:
            try:who.post("/logout")
            except Exception:pass


def main():
    if DEMO_STATE.exists() and json.loads(DEMO_STATE.read_text("utf-8")).get("done"):
        print("Local pilot already initialized. Existing work left untouched.")
        return
    pilot=Pilot()
    try:pilot.seed()
    finally:pilot.logout()


if __name__=="__main__":
    main()
