"""Loopback gateway for user-supplied public Gradio services. Connect to a checked IP for every request."""
import base64
import http.client
import ipaddress
import os
import re
import socket
import ssl
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urljoin, urlsplit

TOKEN = os.environ.get("ASTRO_GATEWAY_TOKEN")
MAX_FILE = 96 << 20


def public_addresses(host, port):
    for family, kind, proto, _, dest in socket.getaddrinfo(host, port, type=socket.SOCK_STREAM):
        ip = ipaddress.ip_address(dest[0])
        if isinstance(ip, ipaddress.IPv6Address):
            if ip.ipv4_mapped or ip.sixtofour or ip.teredo or ip in ipaddress.ip_network("64:ff9b::/96"):
                continue
        if not ip.is_global or ip.is_multicast or ip.is_reserved:
            continue
        yield family,kind,proto,dest


def public_socket(host, port):
    for family,kind,proto,dest in public_addresses(host,port):
        sock = socket.socket(family, kind, proto)
        try:
            sock.settimeout(15)
            sock.connect(dest)
            sock.settimeout(180)
            return sock
        except OSError:
            sock.close()
    raise ValueError("Gradio 地址必须可通过公网访问")


def requested_media(origin, route, link, prefix):
    u = urlsplit(origin)
    resolved = urlsplit(urljoin(origin.rstrip("/") + "/" + route, link))
    base_path = u.path.rstrip("/") + "/"
    if (resolved.scheme, resolved.netloc) != (u.scheme, u.netloc) or not resolved.path.startswith(base_path):
        raise ValueError("cross-origin playlist segment")
    return prefix + resolved.path[len(base_path):] + ("?" + resolved.query if resolved.query else "")


def media(data, origin, route, prefix):
    if not data.startswith(b"#EXTM3U"):
        if not (data.startswith(b"G") or data.startswith(b"\xff") or data[4:8] in (b"ftyp", b"moof", b"styp") or data.startswith(b"ID3")):
            raise ValueError("unsupported stream")
        return data
    lines = []
    for line in data.decode("utf-8").splitlines():
        line = line.strip()
        if line.startswith("#EXT-X-MAP:"):
            m = re.fullmatch(r'#EXT-X-MAP:URI="([^"]+)"', line)
            if not m:
                raise ValueError("unsupported initialization segment")
            line = '#EXT-X-MAP:URI="' + requested_media(origin, route, m[1], prefix) + '"'
        elif line.startswith("#"):
            if not re.fullmatch(r"#(?:EXTM3U|EXT-X-(?:ENDLIST|INDEPENDENT-SEGMENTS|DISCONTINUITY)|EXT-X-(?:VERSION|TARGETDURATION|MEDIA-SEQUENCE|DISCONTINUITY-SEQUENCE):[0-9]+|EXT-X-PLAYLIST-TYPE:(?:EVENT|VOD)|EXTINF:[0-9.]+,.*)", line):
                raise ValueError("unsupported playlist directive")
        elif line:
            line = requested_media(origin, route, line, prefix)
        lines.append(line)
    return ("\n".join(lines) + "\n").encode()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def forward(self):
        conn = None
        try:
            _, token, origin64, route = self.path.split("/", 3)
            if token != TOKEN:
                return self.send_error(403)
            origin = base64.urlsafe_b64decode(origin64 + "===").decode()
            u = urlsplit(origin)
            if u.scheme not in ("http", "https") or not u.hostname or u.username or u.password:
                raise ValueError()
            segment = route.startswith("~media~/")
            if segment:
                route = route[len("~media~/"):]
            port = u.port or (443 if u.scheme == "https" else 80)
            sock = public_socket(u.hostname, port)
            conn = http.client.HTTPConnection(u.hostname, port)
            conn.sock = sock
            if u.scheme == "https":
                conn.sock = ssl.create_default_context().wrap_socket(sock, server_hostname=u.hostname)
            size = int(self.headers.get("Content-Length", "0"))
            if size < 0 or size > MAX_FILE or self.headers.get("Transfer-Encoding"):
                return self.send_error(413)
            headers = {name: self.headers[name] for name in ("Content-Type", "Accept", "Range") if name in self.headers}
            conn.request(self.command, u.path.rstrip("/") + "/" + route, self.rfile.read(size) if size else None, headers)
            r = conn.getresponse()
            if 300 <= r.status < 400:
                return self.send_error(502,"Configure the final Gradio address")
            typ = r.getheader("Content-Type", "application/octet-stream")
            if "\r" in typ or "\n" in typ:
                raise ValueError("invalid response media type")
            is_media = segment or "/stream/" in "/" + route or route.split("?")[0].endswith(".m3u8")
            if not is_media and "text/event-stream" in typ and "/queue/data" in "/" + route:
                self.send_response(r.status); self.send_header("Content-Type", typ); self.end_headers()
                remaining = MAX_FILE
                while remaining:
                    line = r.readline(min(1 << 20, remaining))
                    if not line:
                        break
                    remaining -= len(line)
                    self.wfile.write(line)
                    self.wfile.flush()
                return
            data = r.read(MAX_FILE + 1)
            if len(data)>MAX_FILE: raise ValueError()
            # Do not let a remote playlist direct FFmpeg to arbitrary local files or hosts.
            if is_media:
                data = media(data, origin, route, "/" + token + "/" + origin64 + "/~media~/")
            self.send_response(r.status);self.send_header("Content-Type",typ);self.send_header("Content-Length",str(len(data)));self.end_headers()
            self.wfile.write(data)
        except (ValueError,OSError,http.client.HTTPException):
            try:self.send_error(502,"Public Gradio endpoint unavailable")
            except OSError:pass
        finally:
            if conn:conn.close()

    do_GET=forward
    do_POST=forward
    do_HEAD=forward


if __name__ == "__main__":
    if sys.argv[1:2]==["--check"]:
        try:
            u=urlsplit(sys.argv[2])
            sys.exit(0 if any(public_addresses(u.hostname,u.port or (443 if u.scheme=="https" else 80))) else 1)
        except (ValueError,OSError):
            sys.exit(1)
    if not TOKEN:sys.exit("missing gateway token")
    server=ThreadingHTTPServer(("127.0.0.1",0),Handler)
    print(server.server_port,flush=True)
    server.serve_forever()
