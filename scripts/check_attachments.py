"""A05, A07, A08, B01 & B07. Attachment binding and authorization on the test instance."""
from io import BytesIO
from docx import Document
from scenario import Scenario
from test_client import Client
from check_a import upload,revision,stamp
from test_support import database


def main():
    f=Scenario()
    owner=f.owner
    other=Client("editor")
    aid=f.new_asset()
    asset=f"/assets/{aid}"
    reading=upload(owner,"#123456","主阅读件.png")
    note=upload(owner,"#846521","参考图-"+f.run_id+".png")
    alien=upload(other,"#999991","他人的参考图.png")
    content=BytesIO()
    sample=Document()
    sample.add_paragraph("附属资料。内部作业手顺書。")
    sample.save(content)
    title="工作记录-"+f.run_id+".docx"
    doc=owner.post("/files",files={"file":(title,content.getvalue())})["id"]
    rid,data=revision(owner,f.opts,aid,reading)
    path=f"/revisions/{rid}"
    def get(who=owner,i=rid):
        return next(row for row in who.get(asset)["revisions"] if row["id"]==i)
    def link(upload_id=note,ref=rid):
        return f"/files/{upload_id}/content?purpose=ATTACHMENT&revisionId={ref}"
    owner.post(path,dict(data,version=1,attachmentIds=[note,note]),expected=400)
    owner.post(path,dict(data,version=1,attachmentIds=[note,alien]),expected=403)
    assert get()["version"]==1 and not get()["attachments"]
    assert owner.get("/files",params={"q":"参考图-"+f.run_id,"status":"READY"})["total"]==1
    owner.post(path,dict(data,version=1,attachmentIds=[doc,note]))
    assert [i["id"] for i in get()["attachments"]]==[doc,note]
    assert owner.get("/assets",params={"q":title})["total"]==1
    assert owner.get(link(doc)+"&download=true",raw=True).content==content.getvalue()
    owner.get(link(doc),expected=400)
    owner.get(link().replace("ATTACHMENT","READ"),expected=403)
    owner.post(f"/files/{doc}/discard",expected=404)
    other.get(link(),expected=403)
    Client("admin","COAST").get(link(),expected=404)
    def share(grant):
        return owner.post(asset+"/shares",{"memberId":other.user["id"],"edit":True,"download":grant})["id"]
    share(False)
    assert not get(other)["attachments"] and not get(other)["source"]
    other.get(link(),expected=403)
    other.post(path,dict(data,sourceId=None,attachmentIds=[],version=2),expected=403)
    other.post(path,dict(data,sourceId=None,version=2,changeNote="协作复核"))
    assert len(get()["attachments"])==2 and get()["source"]["id"]==reading
    sid=share(True)
    assert other.get(link(doc)+"&download=true",raw=True).content==content.getvalue()
    owner.post(f"/shares/{sid}/revoke",{"reason":"撤回附件下载测试"})
    other.get(link(),expected=403)
    owner.post(path+"/freeze",{"version":3})
    owner.post(path,dict(data,version=4,attachmentIds=[]),expected=400)
    approval=f.submit_source(rid)
    assert [r["id"] for r in f.lead.get("/approvals/"+str(approval))["snapshot"]["attachments"]]==[doc,note]
    assert f.lead.get(link(),raw=True).content
    f.lead.get(link()+"&download=true",expected=403)
    f.approve(approval)
    f.lead.get(link(),expected=403)
    child=owner.post(asset+"/revisions",dict(data,parentId=rid,attachmentIds=[note,doc],startsAt=stamp()))["id"]
    owner.post(f"/revisions/{child}",dict(data,parentId=rid,attachmentIds=[doc],version=1))
    owner.get(link(ref=child),expected=403)
    assert len(get()["attachments"])==2 and len(get(i=child)["attachments"])==1
    batch=f.launch(f.rules(rid))
    msg=f.inbox(batch["id"],1)
    received=f.person(1).get("/inbox/"+str(msg["id"]))
    assert "attachments" not in received and "source" not in received and received["reading"]["id"]==reading
    f.person(1).get(link(),expected=403)
    f.person(1).get(link(doc)+"&download=true",expected=403)
    with database() as cur:
        cur.execute("SELECT COUNT(*) n FROM revision_attachment WHERE revision_id IN (%s,%s)",(rid,child))
        assert cur.fetchone()["n"]==3
    print("AT-09/14/15 attachment ACL, transaction rollback, DOCX, draft preserve, frozen comparison and review expiry OK")
    print("BT-07 employee receives reading only. PASS attachments",f.run_id)


if __name__=="__main__":main()
