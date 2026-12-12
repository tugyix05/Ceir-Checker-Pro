#!/usr/bin/env python3
"""Fetch a GitHub API path and write the FULL response body to a file.

gh.py truncates printed output to 4000 chars (print(text[:4000])), which breaks
large responses (workflow runs lists, etc.). This writes the complete body.
Usage: gh_get.py <METHOD> <PATH> <OUTFILE> [JSON_BODY_FILE]
"""
import sys, json, urllib.request

sys.path.insert(0, "/opt/muse/skills/custom-connector-setup/bin")
from dynamic_credentials import add_surrogate_to_request, read_response_body

API = "https://api.github.com"


def api_call(method, path, body=None):
    url = API + path
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    if data:
        req.add_header("Content-Type", "application/json")
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    add_surrogate_to_request(req, "custom.github",
                             allowed_hosts=["api.github.com", "github.com"])
    try:
        resp = urllib.request.urlopen(req, timeout=120)
        return resp.status, read_response_body(resp).decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors="replace")


if __name__ == "__main__":
    method, path, out = sys.argv[1], sys.argv[2], sys.argv[3]
    body = json.load(open(sys.argv[4])) if len(sys.argv) > 4 else None
    st, text = api_call(method, path, body)
    open(out, "w").write(text)
    print("HTTP", st, "bytes:", len(text))
