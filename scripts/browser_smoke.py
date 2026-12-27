"""Authenticated, read-only page checks against the running pilot, with screenshots kept locally."""
from playwright.sync_api import sync_playwright, expect
from urllib.parse import urlparse
from pathlib import Path
import argparse
import os
import json
import dev

URL=f"http://{dev.HOST}:{dev.PORTS['frontend']}"
ART=dev.HOME/"browser"
ART.mkdir(exist_ok=True)


def browser_launch(p):
    binary=os.environ.get('CHROME_PATH')
    standard=Path(os.environ.get("PROGRAMFILES","C:/Program Files"))/"Google"/"Chrome"/"Application"/"chrome.exe"
    if not binary and standard.exists():binary=str(standard)
    return p.chromium.launch(executable_path=binary,headless=True,args=["--disable-background-networking"])


def login(page,user,base=URL,test=False,capture=False,tenant="HAILAN"):
    page.goto(base+"/login",wait_until="networkidle")
    if capture:page.screenshot(path=str(ART/"login.png"))
    page.locator("#login-tenant").fill(tenant)
    page.locator("#login-employee").fill(user)
    page.locator("#login-password").fill(dev.environment(test)["DEMO_PASSWORD"])
    page.locator("#login-password").press("Enter")
    page.wait_for_url("**/home",timeout=15000)
    expect(page.get_by_role("navigation",name="工作概览")).to_be_visible(timeout=15000)
    page.wait_for_load_state("networkidle")


def observe(page,problems):
    def check(resp):
        path=urlparse(resp.url).path
        if path.startswith("/api/") and resp.status>=400 and not (path=="/api/me" and resp.status==401):
            problems.append((urlparse(page.url).path,resp.status,path))
    page.on("response",check)
    page.on("pageerror",lambda err:problems.append((urlparse(page.url).path,"JS",str(err)[:100])))


def main():
    ap=argparse.ArgumentParser()
    ap.add_argument("--quick",action="store_true")
    ap.add_argument("--only")
    args=ap.parse_args()
    state=json.loads((dev.HOME/"pilot.json").read_text("utf-8"))
    aid=state["A-017"]
    bid=state["pilot"]
    trid=state[f"task.{state['A-017.v3']}.ja"]
    apid=state[f"translate.{trid}"]
    checks={
        "owner":["/home","/assets",f"/assets/{aid}",f"/distribution/batches/{bid}","/tasks","/tasks?tab=messages","/work/files","/files/transfers",
                 "/assets/archive","/approvals","/translations","/distribution/batches","/distribution/batches/new",
                 f"/distribution/batches/{bid}/edit","/distribution/policies","/distribution/reports","/distribution/issues","/distribution/recalls","/distribution/expiring",
                 "/settings/profile"],
        "lead":["/home","/approvals",f"/approvals/{apid}","/distribution/batches","/distribution/policies","/distribution/batches/new",
                "/distribution/reports","/translations","/distribution/issues","/tasks","/distribution/recalls","/distribution/expiring"],
        "translator":["/home","/translations",f"/translations?task={trid}","/approvals","/work/files"],
        "admin":["/home","/org/members","/org/units","/org/roles","/settings/profile","/admin/audit",
                 "/files/transfers","/distribution/issues","/distribution/changes"],
        "region":["/home","/org/members","/org/units","/distribution/batches",f"/distribution/batches/{bid}",
                  "/distribution/reports","/distribution/changes","/distribution/recalls","/distribution/expiring"],
        "editor":["/assets",f"/assets/{state['A-011']}","/work/files","/translations","/distribution/issues"],
        "E001":["/home","/inbox","/my/assets","/me/receipts","/tasks","/settings/profile"]
    }
    if args.quick:checks={"owner":checks["owner"][:4],"E001":checks["E001"][:2]}
    if args.only:checks={k:v for k,v in checks.items() if k in args.only.split(",")}
    problems=[]
    total=0
    with sync_playwright() as playwright:
        browser=browser_launch(playwright)
        for user,paths in checks.items():
            mobile=user.startswith("E")
            width,height=(390,844) if mobile else (1366,768)
            context=browser.new_context(viewport={"width":width,"height":height},locale="zh-CN",
                        timezone_id="Asia/Shanghai",is_mobile=mobile,has_touch=mobile)
            page=context.new_page()
            observe(page,problems)
            login(page,user,capture=user=="owner")
            if mobile:
                inbox=context.request.get(URL+"/api/inbox?tab=active").json()
                if inbox['items']:paths.append(f"/inbox/{inbox['items'][0]['id']}/read")
            for index,path in enumerate(paths):
                old=len(problems)
                if path!="/home":page.goto(URL+path,wait_until="networkidle")
                expect(page.locator("main")).to_be_visible()
                denied=user=="lead" and path in ("/distribution/policies","/distribution/batches/new")
                if urlparse(page.url).path!=("/403" if denied else urlparse(path).path):
                    problems.append((path,"redirect",urlparse(page.url).path))
                if path=="/tasks?tab=messages":
                    expect(page.get_by_role("button",name="站内消息",exact=False)).to_have_class("tab-btn is-active")
                overflow=page.evaluate("Math.max(document.documentElement.scrollWidth,document.body.scrollWidth)-window.innerWidth")
                if overflow>2:problems.append((path,"page overflow",overflow))
                file=user+"-"+path.strip("/").replace("/","-").replace("?","-").replace("=","-")+".png"
                page.screenshot(path=str(ART/file))
                print(user,path,("OK" if len(problems)==old else problems[old:]),flush=True)
                total+=1
            if mobile:
                page.goto(URL+"/org/members",wait_until="networkidle")
                assert page.url.endswith("/403")
            context.close()
        browser.close()
    print("Checked",total,"authenticated routes. Errors",problems)
    if problems:raise AssertionError(problems)


if __name__=="__main__":main()
