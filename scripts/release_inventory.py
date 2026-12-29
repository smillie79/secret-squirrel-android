"""Build a CycloneDX component inventory and query OSV. Requires Python 3.11+."""
import hashlib
import json
from pathlib import Path
import sys
import tomllib
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "app/build/reports/ss"
LOCK = ROOT / "spike/openmls/rust/Cargo.lock"


def inventory():
    rows = [line.split("\t") for line in (OUT / "maven.tsv").read_text().splitlines() if line.strip()]
    modules = {(g, a) for g, a, v in rows}
    required = {("net.java.dev.jna", "jna"), ("info.guardianproject", "tor-android"),
                ("io.github.webrtc-sdk", "android"), ("com.google.firebase", "firebase-messaging")}
    if required - modules:
        raise ValueError(f"Incomplete production classpath: {sorted(required - modules)}")
    items = {("Maven", g, a, v) for g, a, v in rows}
    for pkg in tomllib.loads(LOCK.read_text())["package"]:
        source = pkg.get("source")
        if not source:  # Local workspace code
            continue
        if source != "registry+https://github.com/rust-lang/crates.io-index":
            raise ValueError(f"Review non-registry crate: {pkg['name']}")
        items.add(("crates.io", "", pkg["name"], pkg["version"]))
    if len(items) == len(modules):
        raise ValueError("No crates found")
    return sorted(items)


def component(item):
    eco, group, name, version = item
    namespace = f"maven/{group}" if group else "cargo"
    def quote(s):
        return urllib.parse.quote(s, safe="")
    purl = f"pkg:{namespace}/{quote(name)}@{quote(version)}"
    entry = dict(type="library", name=name, version=version, purl=purl)
    if group:
        entry["group"] = group
    return entry


def main():
    result = OUT / "osv.json"
    result.unlink(missing_ok=True)
    items = inventory()
    components = list(map(component, items))
    bom = {"bomFormat": "CycloneDX", "specVersion": "1.5", "version": 1,
           "components": components}
    (OUT / "sbom.cdx.json").write_text(json.dumps(bom, indent=2) + "\n")
    report = {"components": len(items), "cargo_lock_sha256": hashlib.sha256(LOCK.read_bytes()).hexdigest(),
              "scope": "Resolved Maven release graph and all crates.io entries in Cargo.lock, including dev dependencies",
              "findings": []}
    for start in range(0, len(items), 100):
        queries = [{"package": {"ecosystem": e, "name": f"{g}:{n}" if g else n},
                    "version": v} for e, g, n, v in items[start:start + 100]]
        request = urllib.request.Request("https://api.osv.dev/v1/querybatch",
            data=json.dumps({"queries": queries}).encode(), headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(request, timeout=45) as response:
            results = json.load(response)["results"]
        if not isinstance(results, list) or len(results) != len(queries):
            raise ValueError("Incomplete OSV batch")
        for i, row in enumerate(results):
            if "error" in row or row.get("next_page_token") or row.get("nextPageToken"):
                raise ValueError("Incomplete OSV result")
            for finding in row.get("vulns", []):
                report["findings"].append([components[start+i]["purl"], finding["id"]])
    result.write_text(json.dumps(report, indent=2) + "\n")
    print(f"Checked {len(items)} components. Advisory matches: {len(report['findings'])}")
    return int(bool(report["findings"]))


if __name__ == "__main__":
    sys.exit(main())
