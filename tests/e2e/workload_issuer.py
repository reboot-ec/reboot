"""Ephemeral CI client-credentials issuer and TLS relay to local Identity."""
import base64
import hmac
import http.client
import json
import os
import ssl
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs


def encode(raw):
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()


def sign(claims):
    header = encode(b'{"alg":"RS256","kid":"e2e","typ":"JWT"}')
    message = header + "." + encode(json.dumps(claims).encode())
    key = os.path.join(os.environ["RUNNER_TEMP"], "sign.pem")
    signature = subprocess.check_output(["openssl", "dgst", "-sha256", "-sign", key],
                                        input=message.encode())
    return message + "." + encode(signature)


def refresh_donation_tokens():
    from pathlib import Path
    directory = Path(os.environ["RUNNER_TEMP"]) / "donation-tokens"
    directory.mkdir(mode=0o700, exist_ok=True)
    while True:
        for provider, operations in (("device", ("eligibility", "reserve", "transfer")),
                                     ("publication", ("eligibility", "hold", "close")),
                                     ("device", ("reader",))):
            for operation in operations:
                client = "publication" if operation == "reader" else "donation"
                scope = "eligibility" if operation == "reader" else operation
                now = int(time.time())
                token = sign(dict(iss="https://127.0.0.1:9443", sub=client, azp=f"reboot-{client}-service",
                                  aud=["reboot-" + provider], scope=f"{provider}:{scope}:donation",
                                  iat=now, exp=now+180))
                temp = directory / "next.tmp"
                temp.write_text(token, encoding="ascii")
                temp.replace(directory / f"{provider}-{operation}.jwt")
        time.sleep(60)


def refresh_recycling_tokens():
    from pathlib import Path
    directory = Path(os.environ.get("RECYCLING_TOKEN_DIRECTORY",
                                  str(Path(os.environ["RUNNER_TEMP"]) / "recycling-tokens")))
    directory.mkdir(mode=0o700, exist_ok=True)
    operations = (("device", ("eligibility", "consent", "reserve", "complete")),
                  ("publication", ("eligibility", "coord", "close")))
    while True:
        for provider, provider_operations in operations:
            for operation in provider_operations:
                now = int(time.time())
                scope = {"consent": "reserve"}.get(operation, operation)
                token = sign(dict(iss="https://127.0.0.1:9443", sub="reboot-recycling-service",
                                  azp="reboot-recycling-service", aud=["reboot-" + provider],
                                  scope=f"{provider}:{scope}:recycling", iat=now, exp=now+180))
                temp = directory / "next.tmp"
                temp.write_text(token, encoding="ascii")
                temp.replace(directory / f"{provider}-{operation}.jwt")
        time.sleep(60)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, status, data):
        raw = json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        if self.path != "/jwks":
            return self.reply(404, {})
        self.reply(200, {"keys": [{"kid": "e2e", "alg": "RS256", "kty": "RSA", "use": "sig",
                                   "n": modulus, "e": "AQAB"}]})

    def read_body(self):
        # Spring's JDK client streams the eligibility JSON without a known length.
        encoding = self.headers.get("Transfer-Encoding", "").lower()
        if not encoding:
            length = int(self.headers.get("Content-Length", 0))
            if not 0 < length <= 4096:
                raise ValueError
            body = self.rfile.read(length)
            if len(body) != length:
                raise ValueError
            return body
        if encoding != "chunked" or "Content-Length" in self.headers:
            raise ValueError
        body = bytearray()
        while True:
            line = self.rfile.readline(128)
            if not line.endswith(b"\r\n"):
                raise ValueError
            size = int(line.partition(b";")[0], 16)
            if not 0 <= size <= 4096 - len(body):
                raise ValueError
            chunk = self.rfile.read(size)
            if len(chunk) != size or self.rfile.read(2) != b"\r\n":
                raise ValueError
            if size == 0:
                if not body:
                    raise ValueError
                return bytes(body)
            body.extend(chunk)

    def do_POST(self):
        try:
            body = self.read_body()
        except ValueError:
            return self.reply(400, {})
        if self.path == "/api/v1/internal/invitation-eligibility":
            conn = http.client.HTTPConnection("127.0.0.1", 8081, timeout=2)
            try:
                conn.request("POST", self.path, body, {"Content-Type": "application/json",
                                                       "Authorization": self.headers.get("Authorization", "")})
                response = conn.getresponse()
                return self.reply(response.status, json.loads(response.read()))
            finally:
                conn.close()
        form = parse_qs(body.decode())
        if form.get("grant_type") != ["client_credentials"]:
            return self.reply(400, {})
        if self.path == "/token" and self.client_address[0] == "127.0.0.1":
            client, audience, scope = "repair", "reboot-device", "device:reserve:repair"
            valid = form.get("client_id") == [client] and hmac.compare_digest(
                form.get("client_secret", [""])[0], os.environ["RESERVATION_CLIENT_SECRET"])
            issuer = "https://127.0.0.1:9443"
        elif self.path == "/protocol/openid-connect/token":
            client, audience, scope = "organization", "reboot-identity", "invitation:verify"
            basic = base64.b64encode(("organization:" + os.environ["INVITATION_CLIENT_SECRET"]).encode()).decode()
            valid = hmac.compare_digest(self.headers.get("Authorization", ""), "Basic " + basic)
            issuer = "https://issuer.test:9443"
        else:
            return self.reply(404, {})
        if not valid or form.get("scope") != [scope]:
            return self.reply(401, {})
        now = int(time.time())
        token = sign(dict(iss=issuer, sub=client, azp=client, aud=[audience], scope=scope, iat=now, exp=now+120))
        self.reply(200, {"token_type": "Bearer", "access_token": token, "expires_in": 120})


if __name__ == "__main__":
    raw = subprocess.check_output(["openssl", "rsa", "-in", "sign.pem", "-noout", "-modulus"])
    modulus = encode(bytes.fromhex(raw.decode().strip().split("=")[1]))
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain("issuer.crt", "tls.pem")
    if os.getenv("E2E_DONATION") == "true":
        threading.Thread(target=refresh_donation_tokens, daemon=True).start()
    if os.getenv("E2E_RECYCLING") == "true":
        threading.Thread(target=refresh_recycling_tokens, daemon=True).start()
    for host in (os.environ["BRIDGE_IP"], "127.0.0.1"):
        server = ThreadingHTTPServer((host, 9443), Handler)
        server.socket = tls.wrap_socket(server.socket, server_side=True)
        if host == "127.0.0.1":
            server.serve_forever()
        else:
            threading.Thread(target=server.serve_forever, daemon=True).start()
