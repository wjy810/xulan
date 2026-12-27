"""Small builders shared by the HTTP checks and the opt-in local pilot."""
from check_a import option, stamp, upload, asset, revision
from test_client import Client
import uuid


class Scenario:
    def __init__(self, password=None):
        self.run_id=uuid.uuid4().hex[:8]
        self.password=password
        self.owner=Client("owner", password=password)
        self.lead=Client("lead", password=password)
        self.translator=Client("translator",password=password)
        self.opts=self.owner.get("/options")
        self.members={}
        self.by_no={m["employeeNo"]:m["id"] for m in self.opts["people"]}

    def person(self, index):
        if index not in self.members:
            self.members[index]=Client(f"E{index:03d}",password=self.password)
        return self.members[index]

    def option(self, kind, code):
        return option(self.opts,kind,code)

    def new_asset(self):
        return asset(self.owner,self.opts,self.run_id+"-"+uuid.uuid4().hex[:5])[0]

    def freeze(self,aid,parent=None,devices=("C200-A","C200-B"),color="#316392"):
        file=upload(self.owner,color)
        rid,_=revision(self.owner,self.opts,aid,file,devices,parent)
        self.owner.post(f"/revisions/{rid}/freeze",{"version":1})
        return rid

    def submit_source(self,rid):
        return self.owner.post(f"/revisions/{rid}/submit",{"reviewerId":self.lead.user["id"]})["id"]

    def approve(self,pid,**extra):
        return self.lead.post(f"/approvals/{pid}/decision",{"action":"APPROVE",**extra})

    def assign(self,rid,lang):
        return self.owner.post(f"/revisions/{rid}/translations", {
            "language":lang,"translatorId":self.translator.user["id"],
            "proofreaderId":self.lead.user["id"],"dueAt":stamp(24),"note":"统一产品与设备术语"})["id"]

    def translate(self,tid,lang):
        file=upload(self.translator,{"en":"#542cac","ja":"#038482"}[lang],f"说明-{lang}.png")
        current=self.translator.get(f"/translations?id={tid}")["items"][0]
        return self.translator.post(f"/translations/{tid}/submit",{"fileId":file,"note":"核对术语及单位","version":current["version"]})["id"]

    def reviewed(self,aid,parent=None,devices=("C200-A","C200-B"),languages=("en","ja")):
        rid=self.freeze(aid,parent,devices)
        self.approve(self.submit_source(rid))
        for lang in languages:
            self.approve(self.translate(self.assign(rid,lang),lang))
        return rid

    def rules(self,rid,devices=("C200-B",),**extra):
        required=extra.get("required",True)
        policy=next(p for p in self.owner.get("/policies") if p["active"] and p["required"]==required and
                    p["name"]==("必读手册" if required else "普通资料"))
        payload={"title":f"受控分发 {self.run_id}","policyId":policy["id"],"revisionId":rid,
            "deviceIds":[self.option("devices",d) for d in devices],
            "departmentIds":[self.option("departments","SERVICE")],"memberIds":[], "includeChildren":True,
            "jobIds":[self.option("jobs","ENGINEER")],"regionIds":[],"excludeIds":[],
            "required":required,"allowDownload":False,"partial":True,"hours":48,"responsibleId":self.lead.user["id"]}
        payload.update(extra)
        return payload

    def preview(self,payload):
        bid=self.owner.post("/batches",payload)["id"]
        self.owner.post(f"/batches/{bid}/preview")
        return self.owner.get(f"/batches/{bid}")

    def submit_batch(self,batch):
        return self.owner.post(f"/batches/{batch['id']}/submit",{"previewId":batch["previewId"],
            "reviewerId":self.lead.user["id"],"confirmGaps":True})["id"]

    def launch(self,payload):
        batch=self.preview(payload)
        self.approve(self.submit_batch(batch),confirmGaps=True)
        return self.batch(batch["id"])

    def batch(self,bid,wait=True):
        from time import monotonic, sleep
        limit=monotonic()+20
        while True:
            item=self.owner.get(f"/batches/{bid}")
            if not wait or item["status"] not in ("RUNNING","SCHEDULED") or monotonic()>limit:
                return item
            sleep(.12)

    def inbox(self,bid,i):
        from test_support import inbox_for
        return inbox_for(self.person(i),bid)

    def read(self,bid,i,sign=True):
        client=self.person(i)
        item=self.inbox(bid,i)
        path=f"/inbox/{item['id']}"
        assert client.get(path+"/content",raw=True).content
        client.post(path+"/open")
        return client.post(path+"/sign") if sign else None
