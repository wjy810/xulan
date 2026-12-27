"""Real browser actions against xulan_test. No stubbed responses or pilot mutations."""
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
import csv
import io
import hashlib
from tempfile import TemporaryDirectory
from PIL import Image
from pathlib import Path
import re
import subprocess as sp
import sys
import time
import requests
from urllib.parse import urlparse
from playwright.sync_api import sync_playwright,expect
from browser_smoke import browser_launch, login, ART
from scenario import Scenario
from check_a import png, revision, upload, asset
from check_b import assert_stats, recall, row_ids, until
from test_support import database, future, new_member, policy
from test_client import Client
import dev

BASE="http://127.0.0.1:5181"
PORT=5181


@contextmanager
def frontend():
    assert dev.our_pid("test") and dev.healthy("test")
    vite=dev.WEB/"node_modules"/"vite"/"bin"/"vite.js"
    assert vite.is_file()
    with (dev.HOME/"vite-browser-test.log").open("wb") as log:
        app=sp.Popen(["node",str(vite),"--config","vite.e2e.config.ts","--strictPort"],cwd=dev.WEB,stdout=log,stderr=sp.STDOUT,creationflags=dev.FLAGS)
        try:
            for _ in range(80):
                if app.poll() is not None:raise RuntimeError("Integration UI unavailable. Inspect vite-browser-test.log.")
                try:
                    if requests.get(BASE+"/api/health",timeout=1).status_code==200:break
                except requests.RequestException:pass
                time.sleep(.25)
            assert app.poll() is None
            yield
        finally:
            if app.poll() is None:
                app.terminate()
                app.wait(timeout=10)


def button(page,name):return page.get_by_role("button",name=name,exact=True)


def new_page(browser,no,problems,mobile=False,tenant="HAILAN"):
    view={"width":390,"height":844} if mobile else {"width":1366,"height":768}
    context=browser.new_context(viewport=view,locale="zh-CN",timezone_id="Asia/Shanghai",has_touch=mobile,is_mobile=mobile)
    page=context.new_page()
    page.set_default_timeout(10000)
    page.on("pageerror",lambda e:problems.append(("JS",str(e)[:140])))
    def response(r):
        path=urlparse(r.url).path
        if not path.startswith("/api/") or r.status<400 or (path=="/api/me" and r.status==401):return
        problems.append((r.status,path))
    page.on("response",response)
    login(page,no,BASE,True,tenant=tenant)
    return page


def shot(page,label):
    page.screenshot(path=str(ART/("test-"+label+".png")))
    assert page.evaluate("document.documentElement.scrollWidth<=innerWidth+1"),label


def keyboard(page,control):
    control.focus()
    expect(control).to_be_focused()
    page.keyboard.press("Enter")


def directory(browser,f,problems):
    """AT-03/04. Scope boundaries, keyboard moves and linked references."""
    admin=Client("admin")
    doc=f.option("departments","DOC")
    label="现场演示"+f.run_id
    payload={"code":"BR"+f.run_id,"name":label,"parentId":doc}
    dept=admin.post("/dict/departments",payload)["id"]
    p=new_page(browser,"admin",problems)
    p.goto(BASE+"/org/units",wait_until="networkidle")
    search=p.get_by_role("searchbox",name="搜索目录")
    expect(search).to_be_visible(timeout=4000)
    search.fill(payload["code"])
    node=button(p,label)
    keyboard(p,node)
    expect(p.get_by_role("heading",name=label,exact=True)).to_be_visible()
    trigger=button(p,"编辑条目")
    keyboard(p,trigger)
    dlg=p.get_by_role("dialog")
    expect(dlg.locator("#d-code")).to_be_disabled()
    dlg.locator("#d-parent").select_option(str(f.option("departments","OPS")))
    review=button(dlg,"预览变更影响")
    keyboard(p,review)
    expect(dlg.locator("#d-reason")).to_be_focused()
    dlg.locator("#d-reason").fill("调入运营管理")
    keyboard(p,review)
    region=dlg.get_by_role("region",name="变更影响")
    expect(region).to_contain_text("技术资料组")
    expect(region).to_contain_text("运营管理部")
    dlg.locator("#d-name").fill(label+"调整")
    expect(region).not_to_be_visible()
    keyboard(p,review)
    expect(region).to_be_visible()
    shot(p,"org-impact")
    keyboard(p,button(dlg,"确认保存"))
    expect(dlg).not_to_be_visible()
    current=next(d for d in admin.get("/dict/departments") if d["id"]==dept)
    assert current["name"]==label+"调整" and current["parentId"]==f.option("departments","OPS")
    search.fill("SERVICE")
    keyboard(p,button(p,"售后技术部"))
    shot(p,"org-tree")
    p.get_by_role("link",name="查看直属成员").click()
    expect(p.locator("#member-department")).to_have_value(str(f.option("departments","SERVICE")))
    expect(p.get_by_role("checkbox",name="含子部门")).not_to_be_checked()
    expect(p.get_by_text("E001",exact=True).first).to_be_visible()
    p.goto(BASE+"/org/products",wait_until="networkidle")
    search.fill("C200-B")
    keyboard(p,button(p,"C200 B 型"))
    keyboard(p,button(p,"编辑条目"))
    dlg.locator("#d-active").uncheck()
    dlg.locator("#d-reason").fill("验证引用保护")
    keyboard(p,button(dlg,"预览变更影响"))
    expect(region).to_contain_text(re.compile(r"在岗关联\s*[1-9]\d* 人"))
    expect(region.get_by_role("alert")).to_contain_text(re.compile("在岗人员|未结批次|策略版本"))
    expect(button(dlg,"确认保存")).to_be_disabled()
    shot(p,"org-model")
    p.keyboard.press("Escape")
    keyboard(p,button(p,"放弃修改"))
    expect(dlg).not_to_be_visible()
    p.context.close()
    local=new_page(browser,"region",problems)
    local.goto(BASE+"/org/units",wait_until="networkidle")
    expect(button(local,"售后技术部")).to_be_visible()
    expect(button(local,"技术资料组")).to_have_count(0)
    keyboard(local,button(local,"设备变型"))
    expect(button(local,"C200 B 型")).to_be_visible()
    expect(button(local,"编辑条目")).to_have_count(0)
    local.context.close()
    print("AT-03/04 directory tree, impact refresh, move, direct members, device blockers and scope verified")


def imports(browser,f,problems):
    """AT-05/06 custom mapping, error export, invalidation, selective update and deep link."""
    admin=Client("admin")
    emp=new_member(f,admin,devices=("C200-A","C200-B"))
    get=lambda:admin.get("/members/"+str(emp.user["id"]))
    old=get()
    p=new_page(browser,"admin",problems)
    p.goto(BASE+"/org/members",wait_until="networkidle")
    trigger=button(p,"批量导入")
    keyboard(p,trigger)
    dialog=p.get_by_role("dialog",name="批量导入成员")
    mode=dialog.locator("#import-mode")
    expect(mode).to_be_focused()
    mode.select_option("UPDATE")
    submit=button(dialog,"确认导入整表")
    check=button(dialog,"开始预检")
    result=dialog.get_by_role("region",name="预检结果")
    def fill(filename,language,devices):
        data=f'人员编号,新姓名,母语,设备清单,角色\r\n{emp.no},不要覆盖,{language},"{devices}",ADMIN\r\n'
        dialog.locator("input[type=file]").set_input_files({"name":filename,"mimeType":"text/csv","buffer":data.encode()})
        for index,key in enumerate(("employeeNo","name","language","deviceCodes")):
            dialog.locator("#column-"+key).select_option(str(index))
        expect(check).to_be_disabled()
        for name in ("工作语言","服务机型"):
            dialog.get_by_role("checkbox",name="更新"+name).check()
        check.click()
        expect(result).to_be_visible()
    fill("有误名单.csv","zz","INVALID")
    expect(submit).to_be_disabled()
    with p.expect_download() as pending:
        dialog.get_by_role("link",name="下载错误行").click()
    download=pending.value
    with download.path().open(encoding="utf-8-sig",newline="") as stream:
        errors=list(csv.reader(stream))
    assert len(errors)==2 and errors[1][:2]==["2",emp.no] and all(k in errors[1][2] for k in ("设备","语言"))
    assert old["version"]==get()["version"]
    fill("修正名单.csv","ja","C200-B,M500-S")
    for change in ("新增机型 M500-S","保留机型 C200-B","移除机型 C200-A","工作语言"):
        expect(result).to_contain_text(change)
    expect(result).not_to_contain_text("不要覆盖")
    expect(submit).to_be_enabled()
    dialog.locator("#column-name").select_option("0")
    expect(result).not_to_be_visible()
    expect(submit).to_be_disabled()
    expect(check).to_be_disabled()
    dialog.locator("#column-name").select_option("1")
    check.click()
    expect(submit).to_be_enabled()
    expect(result.get_by_role("heading")).to_be_focused()
    expect(result.get_by_text("新增机型 M500-S")).to_be_in_viewport()
    p.keyboard.press("Tab")
    expect(button(result,"全部 1")).to_be_focused()
    shot(p,"imports")
    submit.click()
    expect(dialog).not_to_be_visible()
    updated=get()
    assert all(old[k]==updated[k] for k in ("name","departmentId","managerId","roles","status"))
    assert updated["language"]=="ja"
    assert sorted(updated["deviceIds"])==sorted(f.option("devices",d) for d in ("C200-B","M500-S"))
    p.goto(BASE+"/org/imports/new",wait_until="networkidle")
    expect(dialog).to_be_visible()
    expect(mode).to_have_value("CREATE")
    p.keyboard.press("Escape")
    expect(dialog).not_to_be_visible()
    p.reload(wait_until="networkidle")
    expect(trigger).to_be_visible()
    expect(dialog).not_to_be_visible()
    p.context.close()
    print("AT-05/06 keyboard import, error rows download, column mapping, invalidation and selected updates OK")


def catalog(browser,f,problems):
    """A06/AT-12/13 Cross-page selection, filters, authenticated gallery, preview & conflict."""
    prefix="CAT-"+f.run_id
    first,info=asset(f.owner,f.opts,prefix+"-0")
    for i in range(1,21):
        current,_=asset(f.owner,f.opts,prefix+"-"+str(i))
    f.freeze(current)
    p=new_page(browser,"owner",problems)
    p.goto(BASE+"/assets",wait_until="networkidle")
    search=p.get_by_placeholder("搜编号、标题或标签…")
    search.fill(prefix)
    search.press("Enter")
    expect(p.locator(".pagination-info")).to_contain_text("21")
    select=lambda index:p.get_by_role("checkbox",name="选择 T-"+prefix+"-"+str(index),exact=True)
    select(20).check()
    button(p,"下一页").click()
    select(0).check()
    expect(p.locator(".selected-bar")).to_contain_text("已选 2 项")
    button(p,"批量整理").click()
    modal=p.get_by_role("dialog",name="批量整理资产")
    modal.locator("#catalog-category").select_option(label="产品图片")
    modal.locator("#catalog-from").fill("regression")
    modal.locator("#catalog-into").fill("交付")
    button(modal,"预览整理结果").click()
    expect(button(modal,"确认整理 2 项")).to_be_enabled()
    modal.locator("#catalog-add").fill("试装,试装")
    expect(button(modal,"确认整理")).to_be_disabled()
    button(modal,"预览整理结果").click()
    expect(modal.get_by_role("region")).to_contain_text("产品图片")
    shot(p,"catalog")
    f.owner.post(f"/assets/{first}",dict(info,version=1,title="最新标题 "+prefix))
    button(modal,"确认整理 2 项").click()
    expect(modal).to_contain_text("已更新 1 项 · 跳过 1 项")
    expect(modal).to_contain_text("资料已变更")
    button(modal,"完成").click()
    expect(modal).to_be_hidden()
    assert f.owner.get(f"/assets/{first}")["tags"]==info["tags"]
    assert f.owner.get(f"/assets/{current}")["tags"]==["交付",prefix+"-20","试装"]
    button(p,"更多筛选").click()
    advanced=p.locator("form.advanced")
    advanced.get_by_placeholder("完整标签").fill("试装")
    advanced.get_by_label("修订状态").select_option("FROZEN")
    button(p,"应用筛选").click()
    expect(p.locator(".asset-link")).to_have_count(1)
    button(p,"缩略视图").click()
    image=p.locator(".gallery img")
    expect(image).to_be_visible()
    p.wait_for_function("document.querySelector('.gallery img')?.naturalWidth > 0")
    shot(p,"catalog-filters")
    p.locator(".gallery-link").click()
    p.wait_for_url(BASE+f"/assets/{current}")
    button(p,"返回资产库").click()
    expect(p.locator(".gallery-link")).to_be_focused()
    expect(advanced.get_by_placeholder("完整标签")).to_have_value("试装")
    button(p,"重置").click()
    expect(p.locator(".gallery-link")).to_have_count(20)
    p.context.close()
    print("AT-12/13 gallery, combined filters, selected 2 across pages, conflict skipped, original frozen revision protected")


def authoring(browser,f,problems):
    p=new_page(browser,"owner",problems)
    p.goto(BASE+"/assets",wait_until="networkidle")
    initial=f.new_asset()
    duplicate=f.owner.get(f"/assets/{initial}")["code"]
    trigger=button(p,"新建资产").first
    keyboard(p,trigger)
    dialog=p.get_by_role("dialog",name="新建资产")
    expect(dialog).to_be_visible()
    expect(p.locator("#a-title")).to_be_focused()
    p.keyboard.press("Escape")
    expect(dialog).to_be_hidden()
    expect(trigger).to_be_focused()
    keyboard(p,trigger)
    code="UX-"+f.run_id
    title="相机调试与保养 "+f.run_id
    p.locator("#a-title").fill(title)
    p.locator("#a-code").fill(duplicate)
    p.locator("#a-cat").select_option(label="技术手册")
    keyboard(p,button(p,"创建并进入详情"))
    expect(p.locator("#code-error")).to_be_visible()
    expect(p.locator("#a-code")).to_be_focused()
    expect(p.locator("#a-title")).to_have_value(title)
    problems.remove((409,"/api/assets"))
    p.locator("#a-code").fill(code)
    keyboard(p,button(p,"创建并进入详情"))
    p.wait_for_url(re.compile(r"/assets/\d+$"))
    aid=int(urlparse(p.url).path.split("/")[-1])
    expect(p.get_by_role("heading",name=title)).to_be_visible()
    button(p,"新增修订版").first.click()
    p.get_by_role("checkbox",name="C200 B 型").check()
    p.locator("#r-note").fill("相机 B 型安全操作步骤")
    p.locator("#r-start").fill("2026-01-01T08:00")
    p.locator('input[type="file"]').first.set_input_files({"name":"操作手册-日英.png","mimeType":"image/png","buffer":png()})
    expect(p.get_by_role("dialog").get_by_text("操作手册-日英.png",exact=False)).to_be_visible()
    keyboard(p,button(p,"创建修订草稿"))
    expect(button(p,"冻结送审稿")).to_be_enabled()
    p.reload(wait_until="networkidle")
    expect(p.locator(".rev-detail-pane .note-box")).to_contain_text("相机 B 型安全操作步骤")
    keyboard(p,button(p,"冻结送审稿"))
    confirm=button(p,"确认冻结")
    expect(confirm).to_be_visible()
    confirm.focus()
    p.keyboard.press("Tab")
    expect(button(p,"关闭对话框")).to_be_focused()
    p.keyboard.press("Shift+Tab")
    expect(confirm).to_be_focused()
    p.keyboard.press("Enter")
    keyboard(p,button(p,"提交技术审核"))
    p.locator("#sr-rev").select_option(str(f.lead.user["id"]))
    p.locator("#sr-note").fill("请核实设备接线顺序")
    with p.expect_response(lambda r:r.url.endswith("/submit") and r.request.method=="POST") as response:
        keyboard(p,button(p,"确认送审"))
    review=response.value.json()["id"]
    assert response.value.ok
    expect(p.get_by_text("审核中",exact=True).first).to_be_visible()
    shot(p,"submitted")
    button(p,"返回资产库").click()
    search=p.get_by_placeholder("搜编号、标题或标签…")
    search.fill(code)
    search.press("Enter")
    expect(p.locator(".asset-link")).to_have_count(1)
    p.locator(".asset-link").click()
    expect(p.get_by_role("heading",name=title)).to_be_visible()
    button(p,"返回资产库").click()
    expect(p.get_by_placeholder("搜编号、标题或标签…")).to_have_value(code)
    expect(p.locator(".asset-link")).to_be_focused()
    print("AT-12/14 keyboard create and submit after duplicate, actual PNG, draft refresh, filter and focus restored")
    lead=new_page(browser,"lead",problems)
    lead.goto(BASE+f"/approvals/{review}",wait_until="networkidle")
    ret=button(lead,"退回修改")
    keyboard(lead,ret)
    field=lead.locator("#confirm-reason-input")
    expect(field).to_be_focused()
    lead.keyboard.press("Escape")
    expect(field).to_be_hidden()
    expect(ret).to_be_focused()
    expect(lead.locator(".drawer-panel")).to_be_visible()
    keyboard(lead,ret)
    keyboard(lead,button(lead,"确认退回"))
    expect(field).to_be_focused()
    expect(lead.locator("#confirm-reason-error")).to_be_visible()
    field.fill("补充电源安全标志后重提")
    shot(lead,"keyboard-return")
    with lead.expect_response(lambda r:r.url.endswith("/decision")) as result:
        keyboard(lead,button(lead,"确认退回"))
    assert result.value.json()["status"]=="RETURNED"
    assert f.owner.get(f"/approvals/{review}")["opinion"]=="补充电源安全标志后重提"
    print("BT-01/Q07 nested keyboard dialogs, safe Escape, focus trap, field error and return verified")
    lead.context.close()
    p.context.close()


def transfers(browser,f,problems):
    page=new_page(browser,"owner",problems)
    page.goto(BASE+"/files/transfers",wait_until="networkidle")
    input=page.locator('input[type=file]')
    queue=page.locator(".queue")
    with TemporaryDirectory(dir=dev.HOME) as tmp:
        folder=Path(tmp)
        name="说明書-"+f.run_id+".pdf"
        valid=folder/name
        damaged=folder/("损坏-"+f.run_id+".pdf")
        large=folder/("超限-"+f.run_id+".pdf")
        Image.new("RGB",(186,130),"#18729a").save(valid,"PDF")
        damaged.write_bytes(b"not a PDF")
        with large.open("wb") as stream:
            stream.truncate(100*1024**2+1)
        # Throttle one real multipart upload long enough to cancel in flight.
        cdp=page.context.new_cdp_session(page)
        cdp.send("Network.enable")
        cdp.send("Network.emulateNetworkConditions",{"offline":False,"latency":10,"downloadThroughput":1_000_000,"uploadThroughput":256_000})
        slow=folder/("取消-"+f.run_id+".png")
        Image.new("RGB",(1200,900),"#394acb").save(slow,"PNG",compress_level=0)
        try:
            input.set_input_files([slow,valid])
            page.wait_for_function("document.querySelector('.queue-line progress')?.value > 0")
            expect(button(queue,"停止上传")).to_be_visible()
            shot(page,"transfer-progress")
            button(queue,"停止上传").click()
            expect(queue).to_contain_text("已停止传输")
            expect(queue).to_contain_text("通过校验")
        finally:
            cdp.send("Network.disable")
            cdp.detach()
        assert f.owner.get("/files",params={"q":slow.name,"status":"READY"})["total"]==0
        staged=f.owner.get("/files",params={"q":valid.name,"status":"READY"})["items"]
        assert len(staged)==1
        f.owner.post(f"/files/{staged[0]['id']}/discard")
        button(queue,"清除已结束记录").click()
        print("AT-10 throttled byte progress, in-flight cancel and next file OK")
        input.set_input_files([valid,large,damaged])
        expect(queue).to_contain_text("待处理 0 份 · 失败 2 份")
        expect(queue).to_contain_text("超过单件上限")
        expect(queue).to_contain_text("内容损坏")
        expect(queue).to_contain_text("通过校验")
        problems.remove((400,"/api/files"))
        first=f.owner.get("/files?q="+f.run_id+"&status=READY")["items"]
        assert len(first)==1 and first[0]["name"]==name
        assert f.owner.get("/files?q="+f.run_id+"&status=ALL")["total"]==3
        assert Client("editor").get("/files?q="+f.run_id+"&status=ALL")["total"]==0
        f.person(1).get("/files?status=ALL",expected=403)
        input.set_input_files(valid)
        expect(queue).to_contain_text("内容相同")
        Image.new("RGB",(186,130),"#c98d2c").save(valid,"PDF")
        input.set_input_files(valid)
        expect(queue).to_contain_text("同名文件内容不同")
        expect(queue).to_contain_text("待处理 0 份")
        rows=f.owner.get("/files?q="+f.run_id+"&status=READY")["items"]
        assert len(rows)==3 and rows[1]["sha256"]==rows[2]["sha256"]!=rows[0]["sha256"]
        shot(page,"file-queue")
        page.reload(wait_until="networkidle")
        page.get_by_label("文件处理状态").select_option("FAILED")
        field=page.get_by_role("searchbox",name="文件名")
        field.fill(f.run_id)
        field.press("Enter")
        expect(page.locator("tbody tr")).to_have_count(1)
        expect(page.locator("tbody")).to_contain_text(damaged.name)
        expect(page.locator("tbody")).to_contain_text("内容损坏")
        aid=f.new_asset()
        print("AT-10 task list filtered after reload; opening fresh asset",aid,flush=True)
        target=BASE+f"/assets/{aid}"
        response=page.goto(target,wait_until="domcontentloaded")
        assert response.ok and page.url==target,(response.status,page.url)
        expect(page.get_by_role("heading",name=re.compile("回归检查"))).to_be_visible(timeout=15000)
        keyboard(page,button(page,"新增修订版").first)
        page.get_by_role("checkbox",name="C200 B 型").check()
        page.locator("#r-note").fill("复用暂存文件")
        picker=page.locator(".picker").first
        keyboard(page,button(picker,"从暂存区选择"))
        search=picker.get_by_role("searchbox")
        search.fill(f.run_id)
        search.press("Enter")
        choices=picker.locator(".file-choice")
        expect(choices).to_have_count(3)
        expect(picker).not_to_contain_text(damaged.name)
        keyboard(page,choices.first)
        expect(picker.locator(".selection")).to_contain_text(name)
        keyboard(page,button(page,"创建修订草稿"))
        expect(button(page,"冻结送审稿")).to_be_enabled()
        bound=f.owner.get(f"/assets/{aid}")["revisions"]
        assert len(bound)==1 and bound[0]["reading"]["id"]==rows[0]["id"]
        assert f.owner.get("/files?q="+f.run_id+"&status=BOUND")["total"]==1
        assert f.owner.get("/files?q="+f.run_id+"&status=READY")["total"]==2
        f.owner.post(f"/files/{rows[0]['id']}/discard",expected=404)
        for item in rows[1:]:
            f.owner.post(f"/files/{item['id']}/discard")
        assert f.owner.get("/files?q="+f.run_id+"&status=CANCELLED")["total"]==3
        assert f.owner.get(f"/files/{rows[0]['id']}/content?revisionId={bound[0]['id']}",raw=True).content==valid.read_bytes()
        assert not problems,problems
    page.context.close()
    print("AT-10/11 mixed PDF, local oversize refusal, corrupt history, two content digests, private staged picker and one protected binding")


def concurrent_edits(browser,f,problems):
    aid=f.new_asset()
    file=upload(f.owner,"#8b3557","作业原稿.png")
    rid,original=revision(f.owner,f.opts,aid,file)
    f.owner.post(f"/assets/{aid}/shares",{"memberId":f.by_no["editor"],"edit":True,"download":False})
    owner=new_page(browser,"owner",problems)
    editor=new_page(browser,"editor",problems)
    target=BASE+f"/assets/{aid}"
    for p in (owner,editor):
        p.goto(target,wait_until="networkidle")
        keyboard(p,button(p,"编辑草稿 / 换文件"))
    expect(editor.locator(".drawer-body")).not_to_contain_text("已绑定：作业原稿")
    editor.locator("#r-note").fill("协作者已完成修订")
    owner.locator("#r-note").fill("负责人尚未保存")
    keyboard(editor,button(editor,"保存草稿变更"))
    expect(editor.get_by_role("dialog")).to_have_count(0)
    keyboard(owner,button(owner,"保存草稿变更"))
    diff=owner.locator(".conflicts")
    expect(diff.locator("h3")).to_be_focused()
    expect(diff).to_contain_text("协作者已完成修订")
    expect(diff).to_contain_text("负责人尚未保存")
    expect(button(owner,"保存草稿变更")).to_be_disabled()
    expect(owner.locator("#r-note")).to_have_value("负责人尚未保存")
    problems.remove((409,f"/api/revisions/{rid}"))
    current=f.owner.get(f"/assets/{aid}")["revisions"][0]
    assert current["source"]["id"]==file and current["reading"]["id"]==file
    assert current["version"]==2 and current["changeNote"]=="协作者已完成修订"
    assert datetime.fromisoformat(current["startsAt"])==datetime.fromisoformat(original["startsAt"])
    shot(owner,"revision-conflict")
    # Capture the copy command without altering the operator's system clipboard.
    owner.evaluate("navigator.clipboard.writeText=async text=>{window.copiedDraft=text}")
    keyboard(owner,button(owner,"复制我的输入"))
    expect(diff.get_by_role("status")).to_contain_text("已复制")
    assert "负责人尚未保存" in owner.evaluate("window.copiedDraft")
    keyboard(owner,button(owner,"放弃输入并加载最新内容"))
    expect(owner.locator("#r-note")).to_have_value("协作者已完成修订")
    expect(owner.locator("#r-note")).to_be_focused()
    keyboard(owner,button(owner,"取消"))
    keyboard(owner,button(owner,"编辑资料"))
    owner.locator("#ea-title").fill("输入保留 "+f.run_id)
    details=f.owner.get(f"/assets/{aid}")
    meta={key:details[key] for key in ("type","categoryId","departmentId","level","tags","summary","version")}
    latest="另一位编辑已更新 "+f.run_id
    f.owner.post(f"/assets/{aid}",dict(meta,title=latest))
    keyboard(owner,button(owner,"保存修改"))
    expect(diff).to_contain_text(latest)
    expect(diff).to_contain_text("输入保留 "+f.run_id)
    problems.remove((409,f"/api/assets/{aid}"))
    assert f.owner.get(f"/assets/{aid}")["title"]==latest
    keyboard(owner,button(owner,"放弃输入并加载最新内容"))
    expect(owner.locator("#ea-title")).to_have_value(latest)
    owner.locator("#ea-sum").fill("复核后保存最新版本")
    keyboard(owner,button(owner,"保存修改"))
    expect(owner.get_by_role("dialog")).to_have_count(0)
    result=f.owner.get(f"/assets/{aid}")
    assert result["title"]==latest and result["summary"]=="复核后保存最新版本"
    print("AT-13/Q02 two editors, 409 diff and copy, safe reload, hidden source preserved, exact timestamp retained")
    editor.context.close()
    owner.context.close()


def compare_revisions(browser,f,problems):
    aid=f.new_asset()
    original=upload(f.owner,"#7b446b","版本一.png")
    rev,params=revision(f.owner,f.opts,aid,original)
    old_attach=upload(f.owner,"#356789","旧版参考图.png")
    f.owner.post(f"/revisions/{rev}",dict(params,version=1,attachmentIds=[old_attach]))
    f.owner.post(f"/revisions/{rev}/freeze",{"version":2})
    approval=f.submit_source(rev)
    lead=new_page(browser,"lead",problems)
    lead.goto(BASE+f"/approvals/{approval}",wait_until="networkidle")
    lead.get_by_role("button",name=re.compile("工作附件.*旧版参考图")).click()
    expect(lead.locator(".preview-block img")).to_be_visible()
    lead.wait_for_function("document.querySelector('.preview-block img')?.naturalWidth>0")
    lead.context.close()
    f.approve(approval)
    frozen=f.owner.get(f"/approvals/{approval}")["snapshot"]
    p=new_page(browser,"owner",problems)
    p.goto(BASE+f"/assets/{aid}",wait_until="networkidle")
    keyboard(p,button(p,"复制为新草稿"))
    expect(p.get_by_role("checkbox",name="C200 B 型")).to_be_checked()
    p.locator("#r-note").fill("第二版增加检查点")
    p.locator('input[type="file"]').first.set_input_files({"name":"版本二.png","mimeType":"image/png","buffer":png("#286648")})
    expect(p.get_by_role("dialog").get_by_text("版本二.png",exact=False)).to_be_visible()
    attachments=p.get_by_role("region",name="编辑工作附件")
    button(attachments,"移除附件 旧版参考图.png").click()
    for name,color in [("检查点A.png","#278b55"),("检查点B.png","#25198b")]:
        attachments.locator('input[type="file"]').set_input_files({"name":name,"mimeType":"image/png","buffer":png(color)})
        expect(button(attachments,"移除附件 "+name)).to_be_visible()
    expect(attachments.locator(".file-row")).to_have_count(2)
    shot(p,"attachment-list")
    keyboard(p,button(p,"创建修订草稿"))
    expect(button(p,"冻结送审稿")).to_be_enabled()
    versions=f.owner.get(f"/assets/{aid}")["revisions"]
    assert len(versions)==2 and versions[0]["parentId"]==rev and versions[1]["id"]==rev
    assert versions[0]["status"]=="DRAFT" and versions[1]["status"]=="APPROVED"
    draft=versions[0]
    assert [x["name"] for x in draft["attachments"]]==["检查点A.png","检查点B.png"]
    assert [x["id"] for x in versions[1]["attachments"]]==[old_attach]
    files=p.get_by_role("region",name="工作附件")
    with p.expect_download() as received:
        files.get_by_role("link",name="下载附件").first.click()
    assert received.value.path().read_bytes()==png("#278b55")
    keyboard(p,button(p,"版本并排比较"))
    p.locator("#cmp-left").select_option(str(rev))
    p.locator("#cmp-right").select_option(str(draft["id"]))
    changed=p.locator(".diff-table tr.is-diff").filter(has_text="主阅读件")
    expect(changed).to_contain_text("版本一.png")
    expect(changed).to_contain_text("版本二.png")
    differences=p.locator(".diff-table tr.is-diff").filter(has_text="工作附件")
    expect(differences).to_contain_text("旧版参考图.png")
    expect(differences).to_contain_text("检查点B.png")
    expect(p.locator(".diff-table tr.is-diff").filter(has_text="变更摘要")).to_contain_text("第二版增加检查点")
    keyboard(p,button(p,"展开并排正文预览"))
    pairs=p.locator(".side-preview-grid img")
    expect(pairs).to_have_count(2)
    p.wait_for_function("()=>[...document.querySelectorAll('.side-preview-grid img')].every(i=>i.complete&&i.naturalWidth>0)")
    pairs.first.scroll_into_view_if_needed()
    shot(p,"revision-comparison")
    update=dict(params,version=versions[1]["version"],readingId=draft["reading"]["id"])
    assert f.owner.post(f"/revisions/{rev}",update,expected=400)["code"]=="FROZEN_REVISION"
    assert f.owner.get(f"/files/{original}/content?revisionId={rev}",raw=True).content==png("#7b446b")
    assert f.owner.get(f"/approvals/{approval}")["snapshot"]==frozen
    assert not problems,problems
    print("AT-15 new draft from approved history, changed content comparison, two real previews and immutable old approval")
    p.context.close()


def localization(browser,f,problems):
    devices=("C200-A","C200-B")
    no="000"+str(int(f.run_id,16)).zfill(10)
    one=new_member(f,Client("admin"),devices=devices,employee_no=no)
    policy_id,_=policy(f)
    title="操作手册 · Field Guide · 使い方 "+f.run_id
    info={"title":title,"type":"MANUAL","level":"RESTRICTED","categoryId":f.option("categories","MANUAL"),
          "code":"INTL-"+f.run_id,"tags":["i18n"]}
    aid=f.owner.post("/assets",info)["id"]
    name="操作说明-Guide-説明書.png"
    file=upload(f.owner,"#256b97",name)
    rid,_=revision(f.owner,f.opts,aid,file,devices)
    f.owner.post(f"/revisions/{rid}/freeze",{"version":1})
    f.approve(f.submit_source(rid))
    at=future(86400)
    draft=f.preview(f.rules(rid,devices,policyId=policy_id,departmentIds=[],memberIds=[one.user["id"]],startsAt=at))
    assert draft["stats"]["ready"]==2 and draft["personStats"]["ready"]==1 and draft["canSubmit"]
    bid=draft["id"]
    before=f.owner.user["timezone"]
    page=new_page(browser,"owner",problems)
    try:
        for zone,offset in (("Asia/Shanghai",8),("Asia/Tokyo",9)):
            page.goto(BASE+"/settings/profile",wait_until="networkidle")
            page.locator("#prof-tz").select_option(zone)
            keyboard(page,button(page,"保存个人设置"))
            expect(page.get_by_text("个人显示时区已更新")).to_be_visible()
            page.goto(BASE+f"/distribution/batches/{bid}",wait_until="networkidle")
            expected=datetime.fromisoformat(at).astimezone(timezone(timedelta(hours=offset))).strftime("%Y/%m/%d %H:%M")
            expect(page.locator(".ops-meta")).to_contain_text("计划 "+expected)
            expect(page.locator(".header-sub")).to_contain_text(title)
            expect(page.locator(".table-card tbody")).to_contain_text(no)
        button(page,"按人数").click()
        submit=page.get_by_role("button",name=re.compile("^提交审批")).first
        keyboard(page,submit)
        dialog=page.get_by_role("dialog")
        expect(dialog.locator(".summary-banner")).to_contain_text("1 人 · 2 项")
        expect(dialog).to_contain_text("可发 2 项")
        shot(page,"two-devices")
        page.keyboard.press("Escape")
        expect(submit).to_be_focused()
        expect(page.locator(".metrics-strip")).not_to_contain_text("含换版替换")
        button(page,"导出批次 CSV").click()
        panel=page.get_by_role("dialog",name="核对导出清单")
        expect(panel).to_contain_text("1 人 · 2 条明细")
        expect(panel).to_contain_text("阅读件 SHA-256")
        with page.expect_download() as download:
            button(page,"领取 CSV").click()
        data=download.value.path().read_bytes()
        assert data.startswith(b"\xef\xbb\xbf")
        rows=list(csv.DictReader(io.StringIO(data.decode("utf-8-sig"))))
        assert len(rows)==2 and len({r["设备"] for r in rows})==2
        for r in rows:
            assert r["工号"]==no and r["资产标题"]==title and r["阅读件文件名"]==name
            assert r["阅读件 SHA-256"]==hashlib.sha256(png("#256b97")).hexdigest()
            assert datetime.fromisoformat(r["计划生效 UTC"])==datetime.fromisoformat(at)
            assert not r["原始义务编号"] and not r["回执编号"]
        unchanged=f.batch(bid,False)
        assert unchanged["status"]=="DRAFT" and unchanged["previewId"]==draft["previewId"]
        assert not problems,problems
        print("Q08 Shanghai and Tokyo rendered one instant, two devices for one member, original zeroes, UTF-8 title, filename, digest and UTC export")
    finally:
        f.owner.post("/profile",{"timezone":before})
        page.context.close()


def distribution(browser,f,problems):
    aid=f.new_asset()
    rid=f.reviewed(aid,languages=("en",))
    draft=f.preview(f.rules(rid))
    bid=draft['id']
    owner=new_page(browser,"owner",problems)
    owner.goto(BASE+f"/distribution/batches/{bid}",wait_until="networkidle")
    owner.get_by_role("button",name=re.compile("^提交审批")).first.click()
    expect(owner.locator("#sub-rev")).not_to_contain_text("系统管理员")
    expect(owner.locator("#sub-rev")).to_contain_text("陈远")
    owner.locator("#sub-rev").select_option(str(f.lead.user["id"]))
    dialog=owner.get_by_role("dialog")
    dialog.get_by_role("checkbox").check()
    with owner.expect_response(lambda r:r.url.endswith("/submit")) as resp:
        keyboard(owner,dialog.get_by_role("button",name=re.compile("^提交审批")))
    assert resp.value.ok
    pid=resp.value.json()["id"]
    lead=new_page(browser,"lead",problems)
    lead.goto(BASE+f"/approvals/{pid}",wait_until="networkidle")
    expect(lead.locator(".gap-check")).to_contain_text("2 人 · 2 项")
    expect(lead.locator(".gap-alert")).to_contain_text("2 人 · 2 项")
    lead.get_by_role("dialog").get_by_role("checkbox").check()
    keyboard(lead,button(lead,"批准通过"))
    with lead.expect_response(lambda r:r.url.endswith("/decision")) as result:
        keyboard(lead,button(lead,"确认批准"))
    assert result.value.json()["status"]=="APPROVED"
    batch=f.batch(bid)
    assert_stats(batch,delivered=7,held=2,active=7)
    assert not problems,problems
    print("BT-09 browser submit and approve after explicit gap confirmation, verified 7 active and 2 held")
    mobile=new_page(browser,"E001",problems,True)
    inbox=f.inbox(bid,1)
    item=f"/inbox/{inbox['id']}"
    mobile.goto(BASE+item+"/read",wait_until="networkidle")
    submit=button(mobile,"确认收到")
    expect(submit).to_be_enabled()
    view=mobile.locator(".preview-image")
    expect(view).to_be_visible()
    assert view.evaluate("img=>img.complete && img.naturalWidth>0")
    assert f.person(1).get(item)["openedAt"] and not f.person(1).get(item)["signedAt"]
    mobile.get_by_role("button",name="放大",exact=True).click()
    wrap=mobile.locator(".preview-image-wrap")
    assert wrap.evaluate("el=>el.scrollWidth>el.clientWidth && el.querySelector('img').getBoundingClientRect().left>=el.getBoundingClientRect().left")
    button(mobile,"重置缩放").click()
    shot(mobile,"unsigned")
    submit.click()
    shot(mobile,"sign-dialog")
    button(mobile,"取消").click()
    assert not f.person(1).get(item)["signedAt"]
    submit.click()
    button(mobile,"本人确认收到").click()
    expect(mobile.get_by_text("已确认签收",exact=True)).to_be_visible()
    assert f.person(1).get(item)["signedAt"]
    shot(mobile,"signed")
    print("BT-14/15/Q07 390 px rendered file, zoom, cancel then explicit sign with one receipt")
    en=new_page(browser,"E006",problems,True)
    link=f"/inbox/{f.inbox(bid,6)['id']}"
    en.goto(BASE+link+"/read",wait_until="networkidle")
    expect(button(en,"确认收到")).to_be_enabled()
    button(en,"确认收到").click()
    pre=recall(f,batch,row_ids(batch,lambda r:r["language"]=="en")[:1])
    with en.expect_response(lambda r:r.url.endswith("/sign")) as failed:
        button(en,"本人确认收到").click()
    assert failed.value.status==409
    problems.remove((409,"/api"+link+"/sign"))
    expect(en.locator(".expired-banner")).to_be_visible()
    expect(en.locator(".preview-image")).to_have_count(0)
    expect(button(en,"确认收到")).to_have_count(0)
    assert f.person(6).get(link)["signedAt"] is None
    shot(en,"revoked")
    owner.goto(BASE+f"/distribution/recalls/{pre['id']}",wait_until="networkidle")
    expect(owner.get_by_text("E006",exact=False).first).to_be_visible()
    shot(owner,"recall-detail")
    print("BT-16 live revocation during confirmation rejected, old document and sign action removed")
    for p in (owner,lead,mobile,en):p.context.close()


def media(browser,f,problems):
    from check_media import create_movie
    from check_business import selected
    page=new_page(browser,"E002",problems,True)
    observed=[]
    page.on("response",lambda r:observed.append((urlparse(r.url).path,r.status)))
    def deliver(name,content,mime):
        ref=f.owner.post("/files",files={"file":(name,content,mime)})
        rid,_=revision(f.owner,f.opts,f.new_asset(),ref["id"])
        f.owner.post(f"/revisions/{rid}/freeze",{"version":1})
        assert f.approve(f.submit_source(rid))["status"]=="APPROVED"
        pid=policy(f,download=True)[0]
        batch=f.launch(selected(f,rid,f.by_no["E002"],policyId=pid,allowDownload=True))
        item=f"/inbox/{f.inbox(batch['id'],2)['id']}"
        page.goto(BASE+item+"/read",wait_until="domcontentloaded")
        return batch,item
    doc=io.BytesIO()
    second=Image.new("RGB",(640,800),color="#ffc08b")
    Image.new("RGB",(640,800),color="#305b82").save(doc,"PDF",save_all=True,append_images=[second])
    pdf,link=deliver("交接手册-日本語.pdf",doc.getvalue(),"application/pdf")
    sheet=page.locator(".pdf-scroll canvas")
    expect(sheet).to_be_visible(timeout=22000)
    expect(button(page,"确认收到")).to_be_enabled(timeout=15000)
    assert f.person(2).get(link)["openedAt"]
    pixel="c=>[...c.getContext('2d').getImageData(20,20,1,1).data]"
    assert sheet.evaluate(pixel)[0]<100
    width=sheet.evaluate("c=>c.width")
    button(page,"放大").click()
    expect(page.locator(".pdf-scroll")).to_have_attribute("aria-busy","false")
    assert sheet.evaluate("c=>c.width")>width
    button(page,"下一页").click()
    expect(page.locator(".pdf-nav")).to_contain_text("第 2 / 2 页")
    assert sheet.evaluate(pixel)[0]>200
    button(page,"上一页").click()
    expect(page.locator(".pdf-nav")).to_contain_text("第 1 / 2 页")
    with page.expect_download() as downloaded:
        button(page,"下载阅读件").click()
    assert downloaded.value.path().read_bytes()==doc.getvalue()
    assert not f.person(2).get(link)["signedAt"]
    button(page,"确认收到").click()
    button(page,"本人确认收到").click()
    expect(page.get_by_text("已确认签收",exact=True)).to_be_visible()
    expect(sheet).to_be_visible(timeout=15000)
    recall(f,pdf,row_ids(pdf),"WRONG_TARGET")
    with page.expect_response(lambda r:r.url.endswith("/content?download=true")) as rejected:
        button(page,"下载阅读件").click()
    assert rejected.value.status==409
    problems.remove((409,"/api"+link+"/content"))
    expect(page.locator(".expired-banner")).to_be_visible()
    expect(sheet).to_have_count(0)
    expect(page.locator(".change-strip")).to_contain_text("交接手册-日本語.pdf")
    assert page.url.endswith(link+"/read") and f.person(2).get(link)["receiptFile"]["sha256"]==hashlib.sha256(doc.getvalue()).hexdigest()
    shot(page,"pdf-receipt")
    print("A05/B07 mobile 2-page PDF pixels, zoom, download bytes, sign, 409 denial and historical evidence")
    with TemporaryDirectory(dir=dev.HOME,prefix="movie-") as folder:
        movie=Path(folder)/"range.mp4"
        create_movie(movie,4*1024*1024)
        batch,link=deliver("training.mp4",movie.read_bytes(),"video/mp4")
        video=page.locator("video")
        expect(video).to_be_visible()
        expect(button(page,"确认收到")).to_be_enabled(timeout=16000)
        assert video.evaluate("v=>v.videoWidth>0 && v.currentSrc.startsWith(location.origin+'/api/')")
        assert ("/api"+link+"/content",206) in observed
        assert f.person(2).get(link)["openedAt"] and not f.person(2).get(link)["signedAt"]
        recall(f,batch,row_ids(batch),"WRONG_TARGET")
        with page.expect_response(lambda r:r.url.endswith("/content") and r.request.method=="HEAD") as invalid:
            video.evaluate("v=>v.load()")
        assert invalid.value.status==409
        expect(page.locator(".expired-banner")).to_be_visible()
        expect(video).to_have_count(0)
        problems[:]=[p for p in problems if p!=(409,"/api"+link+"/content")]
    assert not problems,problems
    page.context.close()
    print("A05/Q03 mobile MP4 native Range 206, confirmed first frame, revoked stream removed")


def handover(browser,f,problems):
    admin=Client("admin")
    owner=new_page(browser,"owner",problems)
    rid=f.reviewed(f.new_asset(),languages=())
    task=f.assign(rid,"ja")
    next_translator=new_member(f,admin,roles=("TRANSLATOR",))
    owner.goto(BASE+"/translations",wait_until="networkidle")
    row=owner.locator("tr").filter(has_text=f.run_id).first
    button(row,"改派任务").click()
    owner.locator("#next-translator").select_option(str(next_translator.user["id"]))
    owner.locator("#handover-reason").fill("跨班组交接")
    with owner.expect_response(lambda r:r.url.endswith(f"/translations/{task}/reassign")) as changed:
        keyboard(owner,button(owner,"确认改派"))
    assert changed.value.ok and next_translator.get(f"/translations?id={task}")["total"]==1
    assert f.translator.get(f"/translations?id={task}")["total"]==0
    draft=f.preview(f.rules(rid))
    owner.goto(BASE+f"/distribution/batches/{draft['id']}",wait_until="networkidle")
    button(owner,"作废草稿").click()
    dialog=owner.get_by_role("dialog")
    dialog.locator("textarea").fill("放弃未送审计划")
    keyboard(owner,button(dialog,"确认作废"))
    expect(owner.get_by_text("已作废",exact=True).first).to_be_visible()
    expect(button(owner,"作废草稿")).to_have_count(0)
    assert f.batch(draft["id"])["status"]=="DISCARDED"
    owner.context.close()
    old=new_member(f,admin,roles=("REVIEWER",))
    rid=f.freeze(f.new_asset())
    pid=f.owner.post(f"/revisions/{rid}/submit",dict(reviewerId=old.user["id"],note="保密说明"))["id"]
    admin.post(f"/members/{old.user['id']}/status",dict(action="LEAVE",reason="离职测试"))
    org=new_page(browser,"admin",problems)
    org.goto(BASE+"/approvals",wait_until="networkidle")
    org.get_by_role("tab",name="待改派").click()
    org.locator('tr').filter(has_text=f"审批单 #{pid}").get_by_role("button").first.click()
    dlg=org.get_by_role("dialog")
    expect(dlg).not_to_contain_text("保密说明")
    expect(button(dlg,"批准通过")).to_have_count(0)
    expect(dlg.locator("a")).to_have_count(0)
    button(dlg,"改派审批人").click()
    dlg.locator("#re-rev").select_option(str(f.lead.user["id"]))
    dlg.locator("#re-reason").fill("离职后安排接替")
    with org.expect_response(lambda r:r.url.endswith("/decision")) as decided:
        keyboard(org,button(dlg,"确认改派"))
    assert decided.value.ok and f.approve(pid)["status"]=="APPROVED"
    org.context.close()
    assert not problems,problems
    print("AT16/BT03/BT32 owner hands over translation and discards draft, admin reassigns without document access")


def reports(browser,f,problems):
    aid=f.new_asset()
    rid=f.reviewed(aid,languages=("en",))
    draft=f.launch(f.rules(rid))
    bid=draft["id"]
    for i in range(1,8):
        f.read(bid,i,sign=i<=5)
    b=f.batch(bid)
    assert_stats(b,coverage=77.8,signRate=71.4,completion=55.6,openedUnsigned=2)
    assert f.lead.post(f"/batches/{bid}/remind",{"rowIds":row_ids(b)})["count"]==2
    page=new_page(browser,"lead",problems)
    page.goto(BASE+f"/distribution/reports?batchId={bid}",wait_until="networkidle")
    rates=page.locator(".rate-grid")
    for percent in ("77.8%","71.4%","55.6%"):expect(rates).to_contain_text(percent)
    expect(page.locator(".dimension-grid")).to_contain_text("打开未签 2")
    expect(page.locator(".dimension-grid")).to_contain_text("现在可催 0")
    drill=page.get_by_label("下钻统计项")
    table=page.locator(".data-table tbody tr")
    for key,n in (("SIGNED",5),("DELIVERED",7),("HELD",2),("NOW",0),("REMIND",2),("OPENED",2)):
        drill.select_option(key)
        expect(table).to_have_count(n)
    expect(table.first).to_contain_text("E006")
    shot(page,"report")
    page.get_by_role("searchbox",name="搜索明细").fill("E006")
    expect(table).to_have_count(1)
    table.first.scroll_into_view_if_needed()
    shot(page,"report-drill")
    export=button(page,"按当前筛选导出 CSV")
    export.click()
    modal=page.get_by_role("dialog",name="核对导出清单")
    expect(modal).to_contain_text("1 人 · 1 条明细")
    expect(modal).to_contain_text("打开未签")
    expect(modal).to_contain_text("E006")
    shot(page,"export")
    with page.expect_download() as download:
        button(page,"领取 CSV").click()
    data=download.value.path().read_bytes()
    rows=list(csv.DictReader(io.StringIO(data.decode("utf-8-sig"))))
    assert len(rows)==1 and rows[0]["工号"]=="E006" and not rows[0]["回执编号"]
    assert int(rows[0]["发放审批编号"])==b["approvalId"]
    export.click()
    expect(modal).to_contain_text("1 人 · 1 条明细")
    expect(page.get_by_label("最近生成的清单")).to_be_visible()
    f.read(bid,6)
    with page.expect_response(lambda r:r.url.endswith("/download")) as rejected:
        button(page,"领取 CSV").click()
    assert rejected.value.status==409
    problems.remove((409,urlparse(rejected.value.url).path))
    expect(modal.get_by_role("alert")).to_contain_text("清单内容已变化")
    expect(button(page,"领取 CSV")).to_be_disabled()
    page.keyboard.press("Escape")
    expect(modal).to_be_hidden()
    button(page,"刷新报表").click()
    expect(table).to_have_count(0)
    button(page,"清空筛选").first.click()
    expect(table).to_have_count(12)
    drill.select_option("SIGNED")
    expect(table).to_have_count(6)
    button(table.first,"档案").click()
    expect(page.locator(".drawer-body")).to_contain_text("签收回执编号")
    expect(page.locator(".drawer-body")).to_contain_text("初发审批编号")
    page.keyboard.press("Escape")
    page.locator(".time-filter summary").click()
    page.get_by_label("获发开始时间").fill("2040-12-30T08:00")
    page.get_by_label("获发结束时间").fill("2040-12-29T08:00")
    expect(page.locator(".time-error")).to_be_visible()
    expect(export).to_have_count(0)
    page.get_by_label("获发开始时间").fill("2000-12-30T08:00")
    expect(page.locator(".time-error")).to_have_count(0)
    expect(rates).to_contain_text("100.0%")
    expect(table).to_have_count(6)
    button(page,"清空筛选").first.click()
    expect(table).to_have_count(12)
    # Older batches linked from the batch list must not fall back to the latest entry.
    records=f.lead.get("/batches?page=2&size=20")
    if records["items"]:
        historical=records["items"][0]
        page.goto(BASE+f"/distribution/reports?batchId={historical['id']}",wait_until="networkidle")
        expect(page.locator(".meta-bar .code-chip")).to_have_text(historical["code"])
        expect(page.get_by_label("选择统计批次")).to_have_value(str(historical["id"]))
        search=page.get_by_role("searchbox",name="搜索历史批次")
        search.fill(draft["code"])
        search.press("Enter")
        expect(page.locator(".batch-search")).to_contain_text("匹配 1 批")
        page.get_by_label("选择统计批次").select_option(str(bid))
        expect(page.locator(".meta-bar .code-chip")).to_have_text(draft["code"])
    assert not problems,problems
    print("BT-26/27/Q04 three rates, drill to signed/delivered/held/reminder cooldown, scoped CSV matched, stale download refused, past batch and time filter")
    page.context.close()


def policy_issues(browser,f,problems):
    # BT-04, BT-05, BT-17. All actors belong to the isolated test enterprise.
    aid=f.new_asset()
    revision_id=f.reviewed(aid,languages=())
    owner=new_page(browser,"owner",problems)
    owner.goto(BASE+"/distribution/policies",wait_until="networkidle")
    button(owner,"新建策略").first.click()
    title="范围复核 "+f.run_id
    owner.locator("#pol-name").fill(title)
    owner.locator("#pol-dept").select_option(str(f.option("departments","HQ")))
    for label in ("候选部门 技术资料组","候选部门 售后技术部","限定岗位 售后工程师","限定地区 中国","限定设备 C200 B 型"):
        owner.get_by_label(label,exact=True).check()
    for action,no in (("指定人员","E001"),("强制排除","E002")):
        owner.get_by_label("查找策略人员").fill(no)
        owner.get_by_role("checkbox",name=re.compile(action+".*"+no)).check()
    with owner.expect_response(lambda r:r.url.endswith("/policies/validate")) as check:
        button(owner,"校验").click()
    assert check.value.json()["valid"]
    button(owner,"保存并启用").click()
    with owner.expect_response(lambda r:r.url.endswith("/api/policies") and r.request.method=="POST") as saved:
        keyboard(owner,button(owner,"确认启用"))
    pid=saved.value.json()["id"]
    expect(owner.locator("tr").filter(has_text=title)).to_contain_text("强制排除 1 人")
    owner.goto(BASE+f"/distribution/batches/new?policyId={pid}&assetId={aid}",wait_until="networkidle")
    owner.locator("#w-title").fill(title)
    expect(owner.locator("#w-rev")).to_have_value(str(revision_id))
    expect(owner.locator("#w-devices input")).to_have_count(1)
    expect(owner.locator("#w-devices input")).to_be_checked()
    button(owner,"下一步").click()
    for department in ("技术资料组","售后技术部"):
        check=owner.locator("#w-departments").get_by_role("checkbox",name=department)
        expect(check).to_be_checked()
        check.uncheck()
    expect(owner.locator("#w-jobs").get_by_role("checkbox",name="售后工程师")).to_be_checked()
    expect(owner.locator("#w-regions").get_by_role("checkbox",name="中国")).to_be_disabled()
    expect(owner.locator(".picker-row").filter(has_text="E002").get_by_role("checkbox")).to_be_disabled()
    expect(owner.locator(".picker-panel").first.locator(".picker-row").filter(has_text="E001").get_by_role("checkbox")).to_be_checked()
    button(owner,"下一步").click()
    owner.locator("#w-resp").select_option(str(f.lead.user["id"]))
    button(owner,"下一步").click()
    with owner.expect_response(lambda r:r.url.endswith("/api/batches") and r.request.method=="POST") as draft:
        button(owner,"保存并进入影响预览").click()
    bid=draft.value.json()["id"]
    owner.wait_for_url(f"**/distribution/batches/{bid}/preview")
    current=until(lambda:f.batch(bid,False),lambda b:b.get("previewId"))
    assert_stats(current,candidates=1,ready=1,delivered=0)
    assert current["memberIds"]==[f.by_no["E001"]] and current["excludeIds"]==[f.by_no["E002"]]
    f.approve(f.submit_batch(current))
    assert_stats(f.batch(bid),delivered=1,signed=0)
    print("BT-04/05 multi-condition policy, exact scope in wizard, durable preview and approved one-person distribution")

    mobile=new_page(browser,"E001",problems,True)
    path=f"/inbox/{f.inbox(bid,1)['id']}"
    mobile.goto(BASE+path+"/read",wait_until="networkidle")
    expect(button(mobile,"确认收到")).to_be_enabled()
    def report(note):
        button(mobile,"资料有误 / 异议").click()
        mobile.locator("#iss-detail").fill(note)
        with mobile.expect_response(lambda r:r.url.endswith(path+"/issue")) as result:
            button(mobile,"提交异议").click()
        return result.value.json()["id"]
    ticket=report("请复核适用设备")
    expect(mobile.get_by_text(f"异议 #{ticket}",exact=False).first).to_be_visible()
    target=BASE+f"/distribution/issues?issue={ticket}"
    selector=f"查看和处理工单 {ticket}"
    def handle(page,action,note,operation):
        button(page,action).click()
        page.locator("#confirm-reason-input").fill(note)
        with page.expect_response(lambda r:r.url.endswith(f"/issues/{ticket}/"+operation)) as acted:
            page.locator(".confirm-foot .btn-primary").click()
        assert acted.value.ok,acted.value.status
        expect(page.locator(".drawer-panel")).to_have_count(0)
    owner.goto(target,wait_until="networkidle")
    expect(owner.locator("tbody tr")).to_have_count(1)
    button(owner,selector).click()
    owner.get_by_label("处理期限",exact=True).fill("2099-01-10T10:00")
    handle(owner,"本人受理","复核批次范围","accept")
    assert report("现场服务 B 型")==ticket
    expect(mobile.locator(".change-strip").filter(has_text=f"异议 #{ticket}")).to_contain_text("处理中")
    owner.reload(wait_until="networkidle")
    expect(owner.locator("tbody")).to_contain_text("现场服务 B 型")
    keyboard(owner,button(owner,selector))
    owner.get_by_label("转交给",exact=True).select_option(str(f.lead.user["id"]))
    handle(owner,"确认转交","请主管核实","transfer")
    lead=new_page(browser,"lead",problems)
    lead.goto(target,wait_until="networkidle")
    button(lead,selector).click()
    handle(lead,"填写处理结果","确认当前为 B 型适用手册","resolve")
    owner.reload(wait_until="networkidle")
    button(owner,selector).click()
    handle(owner,"关闭工单","内部确认意见无需对外","close")
    mobile.reload(wait_until="networkidle")
    feedback=mobile.locator(".change-strip").filter(has_text=f"异议 #{ticket}")
    expect(feedback).to_contain_text("已关闭")
    expect(feedback).to_contain_text("确认当前为 B 型适用手册")
    expect(feedback).not_to_contain_text("内部确认意见")
    assert not f.person(1).get(path)["signedAt"]
    assert_stats(f.batch(bid),active=1,signed=0)
    shot(mobile,"issue-feedback")
    assert not problems,problems
    for p in (owner,mobile,lead):p.context.close()
    print("BT-17 mobile report, append, accept, transfer, resolve, internal close, still unsigned on the original grant")


def wizard(browser,f,problems):
    # Drop a response after a real commit. No fake data or success response.
    aid=f.new_asset()
    rid=f.reviewed(aid,devices=("C200-B",),languages=("en",))
    rules=f.rules(rid)
    page=new_page(browser,"owner",problems)
    page.goto(BASE+f"/distribution/batches/new?assetId={aid}&policyId={rules['policyId']}",wait_until="networkidle")
    title="批次表单验收 "+f.run_id
    page.locator("#w-title").fill(title)
    dismissals=[]
    def cancel_leaving(dialog):
        dismissals.append(dialog.type)
        dialog.dismiss()
    page.once("dialog",cancel_leaving)
    button(page,"返回批次列表").click()
    expect(page.locator("#w-title")).to_have_value(title)
    assert dismissals==["confirm"]
    expect(page.locator("#w-rev")).to_have_value(str(rid))
    advance=lambda:keyboard(page,button(page,"下一步"))
    advance()
    dept=page.locator("#w-departments").get_by_role("checkbox",name="售后技术部")
    expect(dept).to_be_checked()
    dept.uncheck()
    advance()
    expect(page.locator("#err-recipients")).to_be_visible()
    expect(page.locator("#w-recipients")).to_be_focused()
    dept.check()
    advance()
    page.locator("#w-resp").select_option(str(f.lead.user["id"]))
    page.locator("#w-start").fill("2099-01-10T16:00")
    page.locator("#w-end").fill("2099-01-10T15:00")
    advance()
    expect(page.locator("#err-endsAt")).to_be_visible()
    expect(page.locator("#w-end")).to_be_focused()
    page.locator("#w-end").fill("2099-01-11T15:00")
    advance()
    expect(page.locator("#err-endsAt")).to_be_visible()
    page.locator("#w-end").fill("")
    page.locator("#w-start").fill("")
    advance()
    dropped=[]
    lookups=[]
    written=[]
    def request(req):
        path=urlparse(req.url).path
        if path.startswith("/api/requests/"):lookups.append(path.split("/")[-1])
        if req.method=="POST" and path.startswith("/api/batches"):written.append((path,req.headers["x-request-id"]))
    page.on("request",request)
    def disconnect(route):
        original=route.request
        if original.method!="POST":
            route.continue_()
            return
        response=route.fetch()
        assert response.ok
        dropped.append((response.json()["id"],original.headers["x-request-id"]))
        route.abort("connectionreset")
    page.route("**/api/batches",disconnect)
    page.route("**/api/batches/*/preview",lambda route:route.abort("connectionreset"),times=1)
    keyboard(page,button(page,"保存并进入影响预览"))
    retry=button(page,"重试生成影响预览")
    expect(retry).to_be_visible()
    assert len(dropped)==1 and dropped[0][1] in lookups
    bid=dropped[0][0]
    assert urlparse(page.url).path==f"/distribution/batches/{bid}/edit"
    assert len(written)==2 and written[-1][1] in lookups
    shot(page,"preview-retry")
    retry.click()
    page.wait_for_url(f"**/distribution/batches/{bid}/preview")
    detail=f.owner.get(f"/batches/{bid}")
    expect(page.locator(".header-sub")).to_contain_text(f"预览 #{detail['previewId']}")
    assert len(written)==3 and written[-1]==written[-2] and written[0][0]=="/api/batches",written
    assert detail["title"]==title and detail["version"]==1
    assert_stats(detail,candidates=12,held=2,ready=7)
    with database() as c:
        c.execute("SELECT COUNT(*) n FROM distribution_batch WHERE title=%s",(title,))
        assert c.fetchone()["n"]==1
        c.execute("SELECT COUNT(*) n FROM impact_preview WHERE batch_id=%s",(bid,))
        assert c.fetchone()["n"]==1
    for key in lookups:
        if key!=dropped[0][1]:problems.remove((404,"/api/requests/"+key))
    print("BT-05/Q02/Q07 real wizard fields, saved draft with lost response and interrupted preview; retry reused the same ID")
    page.context.close()


def scale(browser,f,problems):
    with database() as c:
        c.execute("""SELECT b.id,b.preview_id FROM distribution_batch b JOIN tenant t ON t.id=b.tenant_id
                     WHERE t.code='QA1000' AND b.preview_id IS NOT NULL ORDER BY b.id DESC LIMIT 1""")
        batch=c.fetchone()
        assert batch,"Run check_scale.py first"
    page=new_page(browser,"00001",problems,tenant="QA1000")
    page.goto(BASE+f"/distribution/batches/{batch['id']}/preview",wait_until="networkidle")
    expect(page.locator(".header-sub")).to_contain_text(f"预览 #{batch['preview_id']}")
    table=page.locator(".table-card .data-table tbody tr")
    expect(table).to_have_count(20)
    expect(page.locator(".table-card .pagination-info")).to_contain_text("1000")
    expect(table.first).to_contain_text("00001")
    button(page,"下一页").click()
    expect(table.first).to_contain_text("00021")
    button(page,"刷新").click()
    expect(table.first).to_contain_text("00021")
    page.locator(".table-card .filter-chip").filter(has_text="缺译暂缓").click()
    expect(page.locator(".pagination-info")).to_contain_text("200")
    expect(table.first).to_contain_text("00008")
    shot(page,"large-preview")
    page.reload(wait_until="networkidle")
    expect(page.locator(".header-sub")).to_contain_text(f"预览 #{batch['preview_id']}")
    print("B05/Q10 1,000 users, 20 rows mounted, pagination, filter, leading zeroes and stable preview ID")
    page.goto(BASE+"/distribution/batches/new",wait_until="networkidle")
    expect(page.locator(".asset-range")).to_contain_text("10000")
    expect(page.locator("#w-asset option")).to_have_count(21)
    assert not page.locator("#w-asset option").filter(has_text="QA-MANUAL").count()
    button(page,"资产下一页").click()
    expect(page.locator(".asset-range")).to_contain_text("21–40")
    remote=page.locator("#w-asset-search")
    remote.fill("QA-MANUAL")
    remote.press("Enter")
    expect(page.locator(".asset-range")).to_contain_text("共 1 项")
    expect(page.locator("#w-asset option")).to_have_count(2)
    target=page.locator("#w-asset option").filter(has_text="QA-MANUAL")
    page.locator("#w-asset").select_option(target.get_attribute("value"))
    expect(page.locator("#w-rev")).not_to_have_value("0")
    expect(page.locator("#w-devices")).to_contain_text("C200 B 型")
    shot(page,"large-assets")
    print("B04/Q09 10,000 assets paginated; keyboard search selected the reviewed seed outside the first 100")
    page.context.close()


def main():
    problems=[]
    f=Scenario()
    with frontend(),sync_playwright() as playwright:
        browser=browser_launch(playwright)
        try:
            for test in (directory,imports,catalog,authoring,transfers,concurrent_edits,compare_revisions,localization,distribution,media,handover,reports,policy_issues,wizard,scale):
                if len(sys.argv)==1 or test.__name__ in sys.argv[1:]:
                    test(browser,f,problems)
            assert not problems,problems
        except Exception:
            print("Unexpected requests/JS",problems)
            for i,context in enumerate(browser.contexts):
                if context.pages:context.pages[0].screenshot(path=str(ART/f"test-error-{i}.png"))
            raise
        finally:
            browser.close()
    print("PASS browser flow",f.run_id)


if __name__=="__main__":main()
