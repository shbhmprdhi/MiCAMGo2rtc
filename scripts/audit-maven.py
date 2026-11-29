"""Report OSV advisories for resolved Maven dependencies, including transitives.
No credentials or source paths are sent; report incomplete scans explicitly.
"""
import json, pathlib, urllib.request, datetime, sys
root=pathlib.Path("security-report")
report={"checkedAt":datetime.datetime.now(datetime.timezone.utc).isoformat(),"complete":False,"findings":[]}
try:
    packages=json.loads((root/"maven-inventory.json").read_text())
    if not packages:
        raise ValueError("empty Maven inventory")
    report["packageCount"]=len(packages)
    for pkg in packages:
        token=None
        seen=set()
        for _ in range(20):
            query={"version":pkg["version"],"package":{"ecosystem":"Maven","name":pkg["name"]}}
            if token: query["page_token"]=token
            req=urllib.request.Request("https://api.osv.dev/v1/query",data=json.dumps(query).encode(),headers={"Content-Type":"application/json"})
            with urllib.request.urlopen(req,timeout=20) as response:
                data=json.load(response)
            for v in data.get("vulns",[]):
                if v["id"] in seen: continue
                seen.add(v["id"])
                report["findings"].append({"package":pkg,"id":v["id"],"summary":v.get("summary",""),"severity":v.get("severity",[]),"aliases":v.get("aliases",[])})
            token=data.get("next_page_token")
            if not token: break
        else: raise ValueError("OSV pagination limit")
    report["complete"]=True
except Exception as e:
    report["error"]=type(e).__name__
finally:
    root.mkdir(exist_ok=True)
    (root/"maven-osv.json").write_text(json.dumps(report,indent=2))
    print("Maven OSV: complete="+str(report["complete"])+" advisory matches="+str(len(report["findings"])))
    for finding in report["findings"]:
        print("Advisory:",finding["package"]["name"],finding["package"]["version"],finding["id"])
sys.exit(0 if report["complete"] else 2)
