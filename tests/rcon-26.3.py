import os
import socket, struct, sys

HOST = os.environ.get('CG_RCON_HOST', '127.0.0.1')
PORT = int(os.environ.get('CG_RCON_PORT', '25591'))
PASSWORD = os.environ.get('CG_RCON_PASSWORD', '')

if not PASSWORD:
    raise SystemExit('set CG_RCON_PASSWORD before running RCON tests')

def pack(rid, typ, body):
    data = struct.pack('<ii', rid, typ) + body.encode('utf-8') + b'\x00\x00'
    return struct.pack('<i', len(data)) + data

def recv(s):
    raw = s.recv(4)
    if len(raw) < 4:
        return None
    ln = struct.unpack('<i', raw)[0]
    buf = b''
    while len(buf) < ln:
        chunk = s.recv(ln - len(buf))
        if not chunk:
            break
        buf += chunk
    rid, typ = struct.unpack('<ii', buf[:8])
    return rid, typ, buf[8:-2].decode('utf-8', 'replace')

s = socket.create_connection((HOST, PORT), 10)
s.sendall(pack(1, 3, PASSWORD))
print('login:', recv(s))
for cmd in sys.argv[1:]:
    s.sendall(pack(2, 2, cmd))
    print(cmd, '->', recv(s))
s.close()