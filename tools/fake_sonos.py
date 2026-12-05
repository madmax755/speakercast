#!/usr/bin/env python3
"""A minimal fake Sonos player for exercising Speakercast without real hardware.

It implements just enough of the Sonos local UPnP API (port 1400) for the app to discover it
by IP address, start a cast, poll its state and change its volume. When told to Play it pulls
the stream from the phone like a speaker would and writes the bytes to a file, so the result
can be checked with e.g. `ffmpeg -i capture.flac -f null -`.

It does not answer SSDP/mDNS: add it in the app with  ⋮ > Add speaker by IP.

Usage on a LAN (phone and computer on the same Wi-Fi):
    python3 tools/fake_sonos.py --advertise-host <computer-ip> --out capture.flac

Usage with an Android emulator (guest reaches the host as 10.0.2.2; the host reaches the
guest's stream server through a console port redirection):
    adb emu redir add tcp:8090:8090
    python3 tools/fake_sonos.py --advertise-host 10.0.2.2 --rewrite-host 127.0.0.1 --out capture.flac
"""
import argparse
import html
import re
import socket
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

UUID = "RINCON_FAKE0000000001400"
STATE = {
    "uri": "",
    "transport": "STOPPED",
    "volume": 20,
    "bytes": 0,
    "pull_error": None,
    "generation": 0,
}
ARGS = None
LOCK = threading.Lock()


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


def pull(uri, generation):
    """Fetch the stream like a speaker would: plain GET, read until told to stop."""
    http_uri = re.sub(r"^x-rincon-mp3radio://", "http://", uri)
    parsed = urllib.parse.urlparse(http_uri)
    host = ARGS.rewrite_host or parsed.hostname
    port = parsed.port or 80
    try:
        sock = socket.create_connection((host, port), timeout=10)
        sock.settimeout(10)
        request = (
            f"GET {parsed.path} HTTP/1.1\r\nHost: {parsed.hostname}:{port}\r\n"
            "Connection: close\r\nUser-Agent: Linux UPnP/1.0 Sonos/0.0 (FAKE)\r\nicy-metadata: 1\r\n\r\n"
        )
        sock.sendall(request.encode())
        data = b""
        while b"\r\n\r\n" not in data:
            chunk = sock.recv(4096)
            if not chunk:
                raise IOError("connection closed before headers")
            data += chunk
        head, body = data.split(b"\r\n\r\n", 1)
        log("stream response: " + head.decode("latin1").replace("\r\n", " | "))
        if b" 200 " not in head.split(b"\r\n", 1)[0]:
            raise IOError("unexpected status")
        with open(ARGS.out, "wb") as out:
            out.write(body)
            with LOCK:
                STATE["bytes"] = len(body)
                STATE["transport"] = "PLAYING"
            while True:
                with LOCK:
                    if STATE["generation"] != generation:
                        break
                chunk = sock.recv(65536)
                if not chunk:
                    raise IOError("stream ended")
                out.write(chunk)
                out.flush()
                with LOCK:
                    STATE["bytes"] += len(chunk)
        sock.close()
    except Exception as e:  # noqa: BLE001 - report anything
        log(f"pull failed: {e}")
        with LOCK:
            if STATE["generation"] == generation:
                STATE["pull_error"] = str(e)
                STATE["transport"] = "STOPPED"


def soap_response(service, action, inner=""):
    return (
        '<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
        's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>'
        f'<u:{action}Response xmlns:u="urn:schemas-upnp-org:service:{service}:1">{inner}'
        f"</u:{action}Response></s:Body></s:Envelope>"
    )


def topology():
    location = f"http://{ARGS.advertise_host}:{ARGS.port}/xml/device_description.xml"
    state = (
        f'<ZoneGroupState><ZoneGroups><ZoneGroup Coordinator="{UUID}" ID="{UUID}:1">'
        f'<ZoneGroupMember UUID="{UUID}" Location="{location}" ZoneName="{html.escape(ARGS.room)}"/>'
        "</ZoneGroup></ZoneGroups><VanishedDevices/></ZoneGroupState>"
    )
    return f"<ZoneGroupState>{html.escape(state)}</ZoneGroupState>"


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):  # quiet default logging
        pass

    def send(self, status, body, content_type='text/xml; charset="utf-8"'):
        data = body.encode()
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/xml/device_description.xml":
            self.send(
                200,
                '<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device>'
                "<deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType>"
                f"<friendlyName>{ARGS.advertise_host} - Fake Sonos</friendlyName>"
                "<modelName>Sonos Fake</modelName><displayName>Fake</displayName>"
                f"<UDN>uuid:{UUID}</UDN><roomName>{html.escape(ARGS.room)}</roomName>"
                "</device></root>",
            )
        else:
            self.send(404, "")

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length).decode("utf-8", "replace")
        action = self.headers.get("SOAPACTION", "").strip('"').split("#")[-1]
        service = self.path.split("/")[-2] if self.path.count("/") >= 2 else ""

        def arg(name):
            m = re.search(rf"<{name}>(.*?)</{name}>", body, re.S)
            return html.unescape(m.group(1)) if m else ""

        if action not in ("GetTransportInfo", "GetMediaInfo", "GetVolume", "GetGroupVolume"):
            log(f"SOAP {service}.{action}")
        if action == "GetZoneGroupState":
            self.send(200, soap_response("ZoneGroupTopology", action, topology()))
        elif action == "SetAVTransportURI":
            with LOCK:
                STATE["uri"] = arg("CurrentURI")
                STATE["transport"] = "STOPPED"
                STATE["generation"] += 1
                STATE["pull_error"] = None
            log(f"  CurrentURI = {STATE['uri']}")
            log(f"  metadata   = {arg('CurrentURIMetaData')[:300]}")
            self.send(200, soap_response("AVTransport", action))
        elif action == "Play":
            with LOCK:
                STATE["generation"] += 1
                generation = STATE["generation"]
                STATE["transport"] = "TRANSITIONING"
                uri = STATE["uri"]
            if ARGS.no_pull:
                STATE["transport"] = "PLAYING"
            else:
                threading.Thread(target=pull, args=(uri, generation), daemon=True).start()
            self.send(200, soap_response("AVTransport", action))
        elif action == "Stop":
            with LOCK:
                STATE["generation"] += 1
                STATE["transport"] = "STOPPED"
            self.send(200, soap_response("AVTransport", action))
        elif action == "GetTransportInfo":
            with LOCK:
                transport = STATE["transport"]
                status = "ERROR_OCCURRED" if STATE["pull_error"] else "OK"
            self.send(
                200,
                soap_response(
                    "AVTransport", action,
                    f"<CurrentTransportState>{transport}</CurrentTransportState>"
                    f"<CurrentTransportStatus>{status}</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>",
                ),
            )
        elif action == "GetMediaInfo":
            self.send(
                200,
                soap_response(
                    "AVTransport", action,
                    f"<NrTracks>1</NrTracks><CurrentURI>{html.escape(STATE['uri'])}</CurrentURI>",
                ),
            )
        elif action in ("GetVolume", "GetGroupVolume"):
            self.send(
                200,
                soap_response(service, action, f"<CurrentVolume>{STATE['volume']}</CurrentVolume>"),
            )
        elif action in ("SetVolume", "SetGroupVolume"):
            STATE["volume"] = int(arg("DesiredVolume") or 0)
            log(f"  volume = {STATE['volume']}")
            self.send(200, soap_response(service, action))
        elif action == "SnapshotGroupVolume":
            self.send(200, soap_response(service, action))
        else:
            self.send(
                500,
                '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault>'
                "<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>"
                '<UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>401</errorCode></UPnPError>'
                "</detail></s:Fault></s:Body></s:Envelope>",
            )


def main():
    global ARGS
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=1400)
    parser.add_argument("--advertise-host", required=True, help="address the phone uses to reach this machine")
    parser.add_argument("--rewrite-host", help="connect to this host instead of the one in the stream URI")
    parser.add_argument("--room", default="Fake Room")
    parser.add_argument("--no-pull", action="store_true",
                        help="report PLAYING without fetching the stream (phone not reachable from here)")
    parser.add_argument("--out", default="capture.bin", help="file the pulled stream is written to")
    ARGS = parser.parse_args()
    server = ThreadingHTTPServer(("0.0.0.0", ARGS.port), Handler)
    log(f"Fake Sonos '{ARGS.room}' listening on :{ARGS.port}")

    def report():
        last = -1
        while True:
            time.sleep(5)
            with LOCK:
                if STATE["bytes"] != last:
                    last = STATE["bytes"]
                    log(f"state={STATE['transport']} bytes={last}")

    threading.Thread(target=report, daemon=True).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        sys.exit(0)


if __name__ == "__main__":
    main()
