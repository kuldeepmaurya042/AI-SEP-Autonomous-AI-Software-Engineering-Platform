# Authorization probe: a signed-in user who is neither administrator nor member of any project
# requests every GET operation of the OpenAPI document with real IDs. Only self-service and public
# endpoints may answer 2xx.
import json, ssl, sys, urllib.request, http.cookiejar, re
B = "https://172.30.0.11:8443"
ctx = ssl.create_default_context(); ctx.check_hostname = False; ctx.verify_mode = ssl.CERT_NONE
def opener():
    jar = http.cookiejar.CookieJar()
    o = urllib.request.build_opener(urllib.request.HTTPSHandler(context=ctx), urllib.request.HTTPCookieProcessor(jar), urllib.request.ProxyHandler({}))
    return o, jar
def call(o, jar, method, path, body=None):
    xsrf = next((c.value for c in jar if c.name == "XSRF-TOKEN"), "")
    req = urllib.request.Request(B + path, method=method, data=None if body is None else json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json", "X-XSRF-TOKEN": xsrf})
    try:
        with o.open(req, timeout=20) as r: return r.status, r.read()
    except urllib.error.HTTPError as e: return e.code, e.read()
admin_cookie, admin_xsrf = open("/tmp/zap/.auth").read().rstrip("\n").split("\t")
target = sys.argv[1]
# administrator resets the target's password (shown once)
req = urllib.request.Request(B + f"/api/v1/admin/users/{target}/reset-password", method="POST", data=b"{}",
      headers={"Cookie": admin_cookie, "X-XSRF-TOKEN": admin_xsrf, "Content-Type": "application/json"})
o0 = urllib.request.build_opener(urllib.request.HTTPSHandler(context=ctx), urllib.request.ProxyHandler({}))
temp = json.loads(o0.open(req, timeout=20).read())["temporaryPassword"]
o, jar = opener()
call(o, jar, "GET", "/api/v1/system/info")
s, b = call(o, jar, "POST", "/api/v1/auth/login", {"username": "zaptarget", "password": temp}); print("login", s, b[:200])
new = "Probe-" + temp + "-x9"
s, b = call(o, jar, "POST", "/api/v1/auth/password/change", {"currentPassword": temp, "newPassword": new}); print("change", s)
s, b = call(o, jar, "POST", "/api/v1/auth/login", {"username": "zaptarget", "password": new}); print("login", s, b[:200])
spec = json.load(open("/tmp/zap/openapi-ids.json"))
allowed_self = re.compile(r"^/api/v1/(auth/|me|notifications|system/|events/|home|dashboard/me|users/me|projects$|projects/transfers|agent-sessions/mine)")
results = {}
for path, item in sorted(spec["paths"].items()):
    if "get" not in item or "stream" in path: continue
    concrete = path
    for p in item["get"].get("parameters", []):
        if p["in"] == "path": concrete = concrete.replace("{" + p["name"] + "}", str(p["example"]))
    s, b = call(o, jar, "GET", concrete)
    results[path] = s
ok = {p: s for p, s in results.items() if 200 <= s < 300}
print("projects body:", call(o, jar, "GET", "/api/v1/projects")[1][:120]); print("transfers:", call(o, jar, "GET", "/api/v1/ownership-transfers/incoming")[1][:120]); print("400s:", [p for p,s in results.items() if s==400]); print("GET operations probed:", len(results))
print("status counts:", {k: list(results.values()).count(k) for k in sorted(set(results.values()))})
print("2xx answers:")
for p, s in ok.items(): print("  ", s, p, "" if allowed_self.match(p) else "  <-- CHECK")
