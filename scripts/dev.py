"""Local development launcher. Never attaches to an existing MySQL or Redis service."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import signal
import socket
import subprocess as sp
import sys
import time
import urllib.request
import webbrowser

ROOT = Path(__file__).resolve().parents[1]
HOME = ROOT / ".runtime"
BACK = ROOT / "backend"
WEB = ROOT / "frontend"
WIN = os.name == "nt"
HOST = "127.0.0.1"
PORTS = {"mysql": 33179, "redis": 16389, "backend": 8781, "frontend": 5180, "test": 8782}
FLAGS = sp.CREATE_NO_WINDOW if WIN else 0
MYSQL = shutil.which("mysqld") or os.environ.get("MYSQLD")
REDIS = shutil.which("redis-server") or os.environ.get("REDIS_SERVER")
if WIN and not REDIS:
    REDIS = next((str(path) for path in [Path("D:/Redis5.0.14.1/redis-server.exe"),
                                         Path("D:/Redis/redis-server.exe")] if path.exists()), None)
MVN = BACK / ("mvnw.cmd" if WIN else "mvnw")
NPM = shutil.which("npm.cmd" if WIN else "npm")
# MySQL on Windows can misinterpret non-ASCII paths after initialization.
MY = (Path(os.environ["LOCALAPPDATA"]) / "Xulan" /
      hashlib.sha256(str(ROOT).encode()).hexdigest()[:16] / "mysql") if WIN else HOME / "mysql"
TOKEN_FILE = HOME / "local.json"


def need(condition, message):
    if not condition:
        raise RuntimeError(message)


def secret_file(path, data):
    path.write_text(data, encoding="utf-8")
    if not WIN:
        path.chmod(0o600)


def config():
    HOME.mkdir(mode=0o700, parents=True, exist_ok=True)
    if not TOKEN_FILE.is_file():
        need(not (MY / "data" / "mysql").exists(), "已有本地实例但配置缺失，请恢复 .runtime/local.json。")
        cfg = {k: secrets.token_hex(18) for k in ("root", "dev", "test", "redis", "admin")}
        cfg["demo"] = secrets.token_urlsafe(10) + "a7"
        cfg["key"] = secrets.token_hex(6)
        secret_file(TOKEN_FILE, json.dumps(cfg))
    return json.loads(TOKEN_FILE.read_text(encoding="utf-8"))


def environment(test=False):
    cfg = config()
    mode = "test" if test else "dev"
    db = "xulan_" + mode
    env = os.environ.copy()
    env.update({
        "DB_URL": f"jdbc:mysql://{HOST}:{PORTS['mysql']}/{db}?connectionTimeZone=UTC"
                  "&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8&sslMode=PREFERRED"
                  "&allowPublicKeyRetrieval=true&allowMultiQueries=false&rewriteBatchedStatements=true",
        "DB_USER": db,
        "DB_PASSWORD": cfg[mode],
        "REDIS_HOST": HOST,
        "REDIS_PORT": str(PORTS["redis"]),
        "REDIS_PASSWORD": cfg["redis"],
        "CACHE_NAMESPACE": f"xulan-{cfg['key']}-{mode}",
        "FILE_ROOT": str(HOME / ("files-" + mode)),
        "BIND_ADDRESS": HOST,
        "SECURE_COOKIE": "false",
        "DEMO_ENABLED": "true",
        "DEMO_PASSWORD": cfg["admin"] if test else cfg["demo"],
        "PORT": str(PORTS["test" if test else "backend"]),
        "SCHEDULER_ENABLED": ("true" if os.environ.get("XULAN_SCHEDULE_TEST") == "1" else "false") if test else "true",
        "PYTHONUTF8": "1",
    })
    if test:
        env.update({"APP_DISPATCH_POLL": "900", "APP_NOTICE_POLL": "1200", "APP_DEADLINE_POLL": "2000"})
    return env


def open_port(name):
    try:
        with socket.create_connection((HOST, PORTS[name]), timeout=0.35):
            return True
    except OSError:
        return False


def pid_file(name):
    return HOME / f"{name}.pid"


def our_pid(name):
    path = pid_file(name)
    if not path.exists():
        return None
    pid = int(path.read_text().strip())
    if WIN:
        command = (f"$p=Get-CimInstance Win32_Process -Filter 'ProcessId={pid}';"
                   "if ($p) {$p.CommandLine}")
        cmd = sp.run(["powershell.exe", "-NoProfile", "-Command", command],
                     capture_output=True, creationflags=FLAGS).stdout.lower()
    else:
        cmd = sp.run(["ps", "-p", str(pid), "-o", "args="], capture_output=True).stdout.lower()
    marker = {"mysql": b"mysqld", "redis": b"redis-server", "backend": b"xulan.jar",
              "test": b"xulan.jar", "frontend": b"vite"}[name]
    path_marker = {"mysql": b"33179", "redis": b"redis-local.conf", "backend": b"dev-backend",
                   "test": b"dev-test", "frontend": b"5180"}[name]
    if marker in cmd and path_marker in cmd:
        return pid
    return None


def healthy(name):
    if name not in ("test", "backend", "frontend"):
        return open_port(name)
    url = f"http://{HOST}:{PORTS[name]}" + ("/" if name == "frontend" else "/api/health")
    try:
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(url, timeout=2) as r:
            return r.status == 200
    except OSError:
        return False


def spawn(name, args, cwd, env=None, timeout=90):
    if open_port(name):
        need(our_pid(name) and healthy(name), f"{name} 的本地端口 {PORTS[name]} 已被占用，未连接外部服务。")
        return
    need(not our_pid(name), f"已存在 {name} 启动进程，请检查 .runtime 日志。")
    log = HOME / f"{name}.log"
    with log.open("ab") as out:
        p = sp.Popen([str(item) for item in args], cwd=cwd, env=env,
                     stdin=sp.DEVNULL, stdout=out, stderr=sp.STDOUT,
                     creationflags=FLAGS, start_new_session=not WIN)
    pid_file(name).write_text(str(p.pid))
    deadline = time.monotonic() + timeout
    while p.poll() is None and time.monotonic() < deadline:
        if healthy(name):
            print(f"{name} ready on {HOST}:{PORTS[name]}", flush=True)
            return
        time.sleep(0.4)
    raise RuntimeError(f"{name} 未能就绪。检查 {log}")


def infra():
    cfg = config()
    need(MYSQL, "请安装 MySQL 8 并设置 MYSQLD 路径。")
    need(REDIS, "请设置 REDIS_SERVER 为 redis-server 可执行文件。")
    MY.mkdir(parents=True, exist_ok=True)
    print("Database directory", MY, flush=True)
    data = MY / "data"
    base = [MYSQL, "--no-defaults", "--console", f"--datadir={data}", "--mysqlx=OFF",
            "--bind-address=127.0.0.1", f"--port={PORTS['mysql']}", "--skip-log-bin",
            "--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci",
            "--default-time-zone=+00:00", "--innodb-buffer-pool-size=96M",
            "--secure-file-priv=NULL", "--local-infile=OFF"]
    init = MY / "first-start.sql"
    if not (data / "mysql").is_dir():
        need(not open_port("mysql"), "开发 MySQL 端口已占用")
        data.mkdir(exist_ok=True)
        need(not any(data.iterdir()), "开发数据目录已有文件，拒绝覆盖。")
        statements = [f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{cfg['root']}';"]
        for mode in ["dev", "test"]:
            name = "xulan_" + mode
            statements += [f"CREATE DATABASE IF NOT EXISTS {name} DEFAULT CHARSET utf8mb4;",
                           f"CREATE USER IF NOT EXISTS '{name}'@'127.0.0.1' IDENTIFIED BY '{cfg[mode]}';",
                           f"GRANT ALL PRIVILEGES ON {name}.* TO '{name}'@'127.0.0.1';"]
        secret_file(init, "\n".join(statements) + "\n")
        with (HOME / "mysql-init.log").open("wb") as log:
            sp.run([*base, "--initialize-insecure"], cwd=MY, stdout=log, stderr=sp.STDOUT,
                   check=True, creationflags=FLAGS)
    if init.exists():
        base.append(f"--init-file={init}")
    spawn("mysql", base, MY)
    if init.exists():
        init.unlink()
    redis = HOME / "redis"
    redis.mkdir(exist_ok=True)
    conf = redis / "redis-local.conf"
    secret_file(conf, f"bind {HOST}\nport {PORTS['redis']}\nrequirepass {cfg['redis']}\n"
                      'appendonly no\nsave ""\nmaxmemory 64mb\nmaxmemory-policy allkeys-lru\n')
    spawn("redis", [REDIS, "redis-local.conf"], redis)


def stop(name):
    pid = our_pid(name)
    if not pid:
        return
    if name == "mysql":
        mysqladmin = Path(MYSQL).with_name("mysqladmin.exe" if WIN else "mysqladmin")
        credentials = MY / "stop.cnf"
        secret_file(credentials, "[client]\nuser=root\npassword=" + config()["root"] + "\n")
        try:
            sp.run([str(mysqladmin), f"--defaults-file={credentials}", "--protocol=tcp", "-h", HOST,
                    "-P", str(PORTS["mysql"]), "shutdown"], check=True, creationflags=FLAGS)
        finally:
            credentials.unlink(missing_ok=True)
    elif name == "redis":
        def command(*args):
            return ("*" + str(len(args)) + "\r\n" + "".join("$" + str(len(a)) + "\r\n" + a + "\r\n" for a in args)).encode()
        with socket.create_connection((HOST, PORTS["redis"]), timeout=5) as sock:
            sock.sendall(command("AUTH", config()["redis"]))
            need(sock.recv(256).startswith(b"+OK"), "Redis 认证失败")
            sock.sendall(command("SHUTDOWN", "NOSAVE"))
    elif WIN:
        sp.run(["taskkill", "/PID", str(pid), "/T", "/F"], check=True, creationflags=FLAGS,
               stdout=sp.DEVNULL)
    else:
        os.kill(pid, signal.SIGTERM)
    for _ in range(100):
        if not open_port(name):
            pid_file(name).unlink(missing_ok=True)
            print(name, "stopped")
            return
        time.sleep(0.1)
    raise RuntimeError(f"{name} 仍在运行。")


def maven(*goals, test=False):
    if not WIN:
        MVN.chmod(0o755)
    sp.run([str(MVN), "-B", "-ntp", *goals], cwd=BACK, env=environment(test), check=True)


def backend(test=False, build=True):
    name = "test" if test else "backend"
    env = environment(test)
    if build:
        stop(name)
        maven("-DskipTests", "package", test=test)
    if not test:
        secret_file(HOME / "登录信息.txt", "序澜 · 本地试点（仅限本机）\nhttp://127.0.0.1:5180/\n"
                    "企业代码    HAILAN\n初始密码    " + env["DEMO_PASSWORD"] +
                    "\n\n工号与用途\nowner       资料负责人、分发专员\nlead        技术审核、语言校对、分发审批、主管\n"
                    "translator  翻译人员\neditor      协作者、资料负责人\nregion      售后技术部组织管理、区域主管\n"
                    "E001        中文售后工程师\nE006        英语售后工程师\n"
                    "E008        日语售后工程师\nE010        A 型工程师\nadmin       企业管理员\n"
                    "\n另一个隔离企业的代码为 COAST，工号 admin。修改密码后初始密码不再有效。\n")
    # A running JRE locks its jar on Windows. Keep separate process copies so a
    # verification build can never replace the user's running development jar.
    if not open_port(name):
        jar = HOME / name / "xulan.jar"
        jar.parent.mkdir(exist_ok=True)
        shutil.copyfile(BACK / "target" / "xulan.jar", jar)
        spawn(name, ["java", "-Dfile.encoding=UTF-8", "-Djava.awt.headless=true",
                     f"-Dxulan.launch=dev-{name}", "-Xmx640m", "-jar", str(jar)], BACK, env, 120)
    else:
        need(our_pid(name) and healthy(name), f"{name} 端口已被占用，未连接外部服务。")


def frontend():
    need(NPM, "请安装 Node.js 和 npm。")
    vite = WEB / "node_modules" / "vite" / "bin" / "vite.js"
    fingerprint = hashlib.sha256((WEB / "package-lock.json").read_bytes()).hexdigest()
    locked = HOME / "npm-lock"
    if not vite.is_file() or not locked.exists() or locked.read_text() != fingerprint:
        if open_port("frontend"):
            need(our_pid("frontend"), "前端端口由其他服务使用，请先检查 5180。")
            stop("frontend")
        sp.run([NPM, "ci", "--no-audit", "--no-fund"], cwd=WEB, check=True)
        locked.write_text(fingerprint)
    spawn("frontend", ["node", str(vite), "--host", HOST, "--port", str(PORTS["frontend"]), "--strictPort"], WEB)


def current_build():
    jar = BACK / "target" / "xulan.jar"
    if not jar.exists():
        return False
    timestamp = jar.stat().st_mtime_ns
    inputs = [BACK / "pom.xml", *(BACK / "src" / "main").rglob("*")]
    return all(item.stat().st_mtime_ns <= timestamp for item in inputs if item.is_file())


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=["start", "stop", "status", "infra", "backend", "frontend",
                                     "test", "stop-test", "verify", "stop-api", "stop-ui"])
    p.add_argument("--no-build", action="store_true")
    p.add_argument("--reuse", action="store_true", help="reuse the current build and running development API on start")
    p.add_argument("--open", action="store_true", help="open the local site in the default browser after startup")
    p.add_argument("--no-pilot", action="store_true", help="skip the local document walkthrough")
    args = p.parse_args()
    if args.action == "status":
        for name, port in PORTS.items():
            print(name, port, "ready" if our_pid(name) and healthy(name) else "stopped or external")
    elif args.action == "stop":
        for name in ["frontend", "backend", "test", "redis", "mysql"]:
            stop(name)
    elif args.action == "stop-test":
        stop("test")
    elif args.action == "stop-api":
        stop("backend")
    elif args.action == "stop-ui":
        stop("frontend")
    else:
        if args.action != "frontend":
            infra()
        if args.action == "verify":
            stop("test")
            maven("verify", "-Dxulan.integration=true", test=True)
        if args.action in {"backend", "start", "test"}:
            build = not args.no_build
            if args.action == "start" and args.reuse and current_build():
                build = False
                running = HOME / "backend" / "xulan.jar"
                if open_port("backend") and running.is_file():
                    if running.stat().st_mtime_ns < (BACK / "target" / "xulan.jar").stat().st_mtime_ns:
                        with running.open("rb") as live, (BACK / "target" / "xulan.jar").open("rb") as target:
                            changed = hashlib.file_digest(live,"sha256").digest() != hashlib.file_digest(target,"sha256").digest()
                        if changed:
                            stop("backend")
            backend(args.action == "test", build)
        if args.action == "start" and not args.no_pilot:
            sp.run([sys.executable, "-X", "utf8", str(ROOT / "scripts" / "seed_demo.py")], cwd=ROOT, check=True)
        if args.action in {"frontend", "start"}:
            frontend()
            url=f"http://{HOST}:{PORTS['frontend']}/"
            print(url, " 本地账号见 .runtime/登录信息.txt")
            if args.open:
                webbrowser.open_new_tab(url)


if __name__ == "__main__":
    main()
