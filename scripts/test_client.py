"""HTTP integration helpers for the isolated, loopback-only test profile."""
import uuid
import requests
import dev

BASE = f"http://127.0.0.1:{dev.PORTS['test']}/api"
VERIFY = True


class Client:
    def __init__(self, no, tenant="HAILAN", password=None):
        self.s = requests.Session()
        self.s.trust_env = False
        self.s.verify = VERIFY
        self.no = no
        self.csrf = None
        self.user = self.post("/login", {"tenantCode": tenant, "employeeNo": no,
                              "password": password or dev.environment(True)["DEMO_PASSWORD"]})
        self.csrf = self.user.pop("csrf")

    def call(self, method, path, data=None, expected=200, key=None, files=None, raw=False, **options):
        headers = {"X-Request-Id": key or str(uuid.uuid4())}
        if self.csrf:
            headers["X-CSRF-Token"] = self.csrf
        r = self.s.request(method, BASE+path, json=data if not files else None, data=data if files else None,
                           headers=headers, files=files, timeout=35, **options)
        if r.status_code != expected and not (expected==200 and r.status_code in (201,204)):
            detail = (r.text[:350] if r.status_code>=400 else "unexpected success")
            raise AssertionError(f"{self.no} {method} {path}: expected {expected} got {r.status_code}: {detail}")
        if raw:
            return r
        return r.json() if r.content else None

    def get(self, path, **kw):
        return self.call("GET", path, **kw)

    def post(self, path, data=None, **kw):
        return self.call("POST", path, {} if data is None else data, **kw)
