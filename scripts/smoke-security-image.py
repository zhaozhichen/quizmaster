#!/usr/bin/env python3
"""Exercise an image with an isolated mock authority and private temporary state."""
import argparse
import json
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[1]


def command(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, text=True).strip()


def address(container):
    info = json.loads(command("docker", "inspect", container))[0]
    return next(iter(info["NetworkSettings"]["Networks"].values()))["IPAddress"]


def request(url, cookie="", method="GET"):
    req = urllib.request.Request(url, headers={"Cookie": cookie}, method=method)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as error:
        return error.code, error.read()


def wait_ready(url):
    deadline = time.monotonic() + 50
    while time.monotonic() < deadline:
        try:
            if request(url + "/externalapi/healthcheck/")[0] == 200:
                return
        except (urllib.error.URLError, ConnectionError):
            pass
        time.sleep(0.5)
    raise RuntimeError("Candidate did not become healthy")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True)
    parser.add_argument("--report", required=True)
    args = parser.parse_args()
    suffix = secrets.token_hex(4)
    network, auth, app = ["quiz-security-" + part + suffix for part in ["net-", "auth-", "app-"]]
    report = {}
    with tempfile.TemporaryDirectory(prefix="quiz-runtime-smoke-") as temp:
        temp = Path(temp)
        state = temp / "state"
        state.mkdir()
        authority = temp / "authority.js"
        authority.write_text('''const http=require('http'); let active=true;
http.createServer((q,r)=>{if(q.url==='/revoke'){active=false;r.end('ok');return;}
const cookie=q.headers.cookie||'';const admin=cookie.includes('fixture=admin');
const member=cookie.includes('fixture=member');
if(!active||(!admin&&!member)||q.headers['x-forwarded-host']!=='quizmaster.ktizo.io'||
(q.headers['x-ktizo-require-admin']==='true'&&!admin)){r.writeHead(401);r.end();return;}
r.writeHead(200,{'X-Auth-Status':'authenticated','X-User-Id':'1','X-User-Admin':String(admin)});r.end('ok');
}).listen(3000,'0.0.0.0');''')
        try:
            command("docker", "network", "create", "--internal", network)
            command("docker", "run", "-d", "--name", auth, "--network", network, "--network-alias", "auth",
                    "-v", str(authority) + ":/authority.js:ro", "--entrypoint", "node", "ktizo-auth", "/authority.js")
            password = secrets.token_urlsafe(24)
            command("docker", "run", "-d", "--name", app, "--network", network,
                    "-e", "PLAY_HTTP_SECRET_KEY=" + secrets.token_hex(32),
                    "-e", "PASSWORD=" + password, "-e", "QUIZMASTER_STATE_PATH=/data/state.json",
                    "-v", str(state) + ":/data", "-v", str(ROOT / "conf/quiz") + ":/app/conf/quiz:ro", args.image)
            url = "http://" + address(app) + ":9000"
            wait_ready(url)
            assert request(url + "/externalapi/healthcheck/", method="HEAD")[0] == 200
            assert request(url + "/scalajsapi/getInitialData")[0] == 401
            status, data = request(url + "/scalajsapi/getInitialData", "fixture=member")
            assert status == 200, "Member initialization failed"
            assert password.encode() not in bytes(b ^ 0xbd for b in data), "Secret leaked in initial model"
            assert request(url + "/scalajsapi/getInitialData", "fixture=admin")[0] == 200
            assert request(url + "/rounds/*/", "fixture=member")[0] == 401
            assert request(url + "/rounds/*/", "fixture=admin")[0] == 200
            report["startup_and_initialization"] = "passed"
            before = command("docker", "exec", app, "sha256sum", "/data/state.json").split()[0]
            command("docker", "restart", app)
            wait_ready(url)
            assert request(url + "/scalajsapi/getInitialData", "fixture=admin")[0] == 200
            after = command("docker", "exec", app, "sha256sum", "/data/state.json").split()[0]
            assert before == after, "Snapshot changed across restart"
            report["container_restart_snapshot"] = "passed"
            stream = socket.create_connection((address(app), 9000), timeout=5)
            stream.sendall(b"GET /websocket/hydropush/0/ HTTP/1.1\r\nHost: quizmaster.ktizo.io\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\nCookie: fixture=member\r\nOrigin: https://quizmaster.ktizo.io\r\n\r\n")
            data = b""
            while b"\r\n\r\n" not in data:
                data += stream.recv(4096)
            header, data = data.split(b"\r\n\r\n", 1)
            assert b" 101 " in header.split(b"\r\n")[0], "WebSocket handshake failed"
            request("http://" + address(auth) + ":3000/revoke")
            started = time.monotonic()
            closed = False
            while time.monotonic() - started < 38:
                while len(data) < 2:
                    try:
                        packet = stream.recv(4096)
                    except socket.timeout:
                        if time.monotonic() - started >= 38:
                            raise AssertionError("Revoked WebSocket remained open")
                        continue
                    if not packet:
                        closed = True
                        break
                    data += packet
                if closed:
                    break
                opcode, length = data[0] & 15, data[1] & 127
                prefix = 2
                if length in [126, 127]:
                    size = 2 if length == 126 else 8
                    while len(data) < prefix + size:
                        data += stream.recv(4096)
                    length = int.from_bytes(data[prefix:prefix + size], "big")
                    prefix += size
                while len(data) < prefix + length:
                    data += stream.recv(4096)
                data = data[prefix + length:]
                if opcode == 8:
                    closed = True
                    break
            stream.close()
            assert closed, "Revoked WebSocket remained open"
            report["websocket_revocation_seconds"] = round(time.monotonic() - started, 2)
            report["java_version"] = command("docker", "exec", app, "java", "-version").splitlines()[0]
            report["status"] = "passed"
        finally:
            try:
                logs = command("docker", "logs", app)
                logpath = Path(args.report).with_suffix(".log")
                logpath.write_text(logs)
                logpath.chmod(0o600)
            except subprocess.CalledProcessError:
                pass
            for container in [app, auth]:
                subprocess.run(["docker", "rm", "-f", container], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            subprocess.run(["docker", "network", "rm", network], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            Path(args.report).write_text(json.dumps(report, indent=2))
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
