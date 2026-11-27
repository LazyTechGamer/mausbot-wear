#!/usr/bin/env python3
"""Forward 127.0.0.1:<lport> -> <host>:<rport> over a given interface (default wlp10s0).
Needed because this PC's wired link can't reach the watch on the LAN; Wi-Fi can.
Usage: wifi-forward.py <lport> <host> <rport> [iface]"""
import socket, sys, threading
lport, host, rport = int(sys.argv[1]), sys.argv[2], int(sys.argv[3])
iface = (sys.argv[4] if len(sys.argv) > 4 else "wlp10s0").encode()
def pipe(a, b):
    try:
        while (d := a.recv(65536)): b.sendall(d)
    except OSError: pass
    finally:
        for s in (a, b):
            try: s.shutdown(socket.SHUT_RDWR)
            except OSError: pass
srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(("127.0.0.1", lport)); srv.listen(4)
print(f"forwarding 127.0.0.1:{lport} -> {host}:{rport} via {iface.decode()}", flush=True)
while True:
    c, _ = srv.accept()
    r = socket.socket(); r.setsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, iface); r.settimeout(15)
    try: r.connect((host, rport)); r.settimeout(None)
    except OSError as e: print("connect failed:", e, flush=True); c.close(); continue
    threading.Thread(target=pipe, args=(c, r), daemon=True).start()
    threading.Thread(target=pipe, args=(r, c), daemon=True).start()
