#!/usr/bin/env python3
"""Local mTLS loopback handshake test using certs from generate-ca-and-peers.sh.

Both sides present CA-signed EC certificates and verify the peer against the
local CA (CERT_REQUIRED both ways). Also checks that a client with no
certificate is rejected. Loopback only; proves X.509/mTLS configuration,
not Android Keystore or Wi-Fi Direct behaviour.
Usage: mtls_handshake.py [cert-dir]"""
import socket, ssl, sys, threading

cert_dir = sys.argv[1] if len(sys.argv) > 1 else "mtls-certs"

def ctx(cert, key):
    c = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER if cert == "server" else ssl.PROTOCOL_TLS_CLIENT)
    c.minimum_version = ssl.TLSVersion.TLSv1_2
    c.load_cert_chain(f"{cert_dir}/{cert}.pem", f"{cert_dir}/{cert}-key.pem")
    c.load_verify_locations(cafile=f"{cert_dir}/ca.pem")
    c.verify_mode = ssl.CERT_REQUIRED
    return c

server_ctx = ctx("server", "server-key")
listener = socket.socket(); listener.bind(("127.0.0.1", 0)); listener.listen(2)
port = listener.getsockname()[1]
results = {}

def serve():
    for name in ("good-client", "no-cert-client"):
        try:
            raw, _ = listener.accept(); raw.settimeout(5)
            with server_ctx.wrap_socket(raw, server_side=True) as tls:
                results[name] = tls.getpeercert()["subject"]
                tls.sendall(b"mtls-ok")
        except Exception as e:  # rejected handshake lands here
            results[name] = f"rejected: {type(e).__name__}"

t = threading.Thread(target=serve, daemon=True); t.start()

with ctx("client", "client-key").wrap_socket(
        socket.create_connection(("127.0.0.1", port), timeout=5),
        server_hostname="localhost") as tls:
    assert tls.recv(64) == b"mtls-ok", "server did not confirm"
    print("mTLS handshake ok, server cert subject:", tls.getpeercert()["subject"])

anon = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
anon.load_verify_locations(cafile=f"{cert_dir}/ca.pem")
try:
    with anon.wrap_socket(socket.create_connection(("127.0.0.1", port), timeout=5),
                          server_hostname="localhost") as tls:
        tls.recv(64)
    raise SystemExit("FAIL: certificate-less client was accepted")
except (ssl.SSLError, ConnectionResetError, BrokenPipeError) as e:
    print("certificate-less client rejected as required:", type(e).__name__)

t.join(timeout=10); listener.close()
print("server saw:", results)
print("mtls_handshake: PASS")
