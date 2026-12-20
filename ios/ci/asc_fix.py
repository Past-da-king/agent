import os, time, json, urllib.request, jwt
kid, iss, key = os.environ["ASC_KEY_ID"], os.environ["ASC_ISSUER_ID"], os.environ["ASC_KEY_P8"]
APP = "6849826883"
def tok():
    return jwt.encode({"iss": iss, "iat": int(time.time()), "exp": int(time.time()) + 900, "aud": "appstoreconnect-v1"}, key, algorithm="ES256", headers={"kid": kid})
def call(method, path, body=None):
    req = urllib.request.Request("https://api.appstoreconnect.apple.com" + path, method=method,
        data=json.dumps(body).encode() if body else None, headers={"Authorization": "Bearer " + tok(), "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req) as r:
            t = r.read(); return json.loads(t) if t else {}
    except urllib.error.HTTPError as e:
        print("HTTP", e.code, method, path, e.read().decode()[:400]); return {}
b = call("GET", f"/v1/builds?filter[app]={APP}&sort=-uploadedDate&limit=4&include=buildBetaDetail,preReleaseVersion")
inc = {i["id"]: i for i in b.get("included", [])}
groups = call("GET", f"/v1/apps/{APP}/betaGroups").get("data", [])
for g in groups: print("group", g["id"], g["attributes"]["name"], "internal", g["attributes"].get("isInternalGroup"), "allBuilds", g["attributes"].get("hasAccessToAllBuilds"))
for x in b.get("data", []):
    a = x["attributes"]
    det = inc.get(x["relationships"]["buildBetaDetail"]["data"]["id"], {}).get("attributes", {}) if x["relationships"].get("buildBetaDetail", {}).get("data") else {}
    print("build", x["id"], a["version"], a["processingState"], "enc", a.get("usesNonExemptEncryption"), "expired", a["expired"], "internal", det.get("internalBuildState"))
    if a["processingState"] == "VALID" and a.get("usesNonExemptEncryption") is None:
        call("PATCH", f"/v1/builds/{x['id']}", {"data": {"type": "builds", "id": x["id"], "attributes": {"usesNonExemptEncryption": False}}})
        print("  set encryption false")
    if a["processingState"] == "VALID":
        for g in groups:
            if g["attributes"].get("isInternalGroup") and not g["attributes"].get("hasAccessToAllBuilds"):
                call("POST", f"/v1/betaGroups/{g['id']}/relationships/builds", {"data": [{"type": "builds", "id": x["id"]}]})
                print("  added to group", g["attributes"]["name"])
