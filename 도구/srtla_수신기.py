#!/usr/bin/env python3
"""SRTLA 수신기 (파이썬만 있으면 됨) — 휴대폰이 여러 회선으로 보낸 것을 합쳐서 일반 SRT 로 OBS 에 넘겨 줍니다.

  python srtla_수신기.py --listen 5000 --to 127.0.0.1:9000

OBS: 미디어 소스 입력  srt://127.0.0.1:9000?mode=listener&latency=2000000  (OBS 는 마이크로초)
공유기에서 UDP 5000 포트를 이 PC 로 열어 주세요(포트 포워딩) · 윈도우 방화벽도 UDP 5000 허용.
규격은 공개된 SRTLA(Belabox) 프로토콜을 따릅니다. 이 파일은 직접 새로 쓴 것입니다.
"""
import argparse, os, selectors, socket, struct, sys, time

KEEP, ACK, REG1, REG2, REG3, ERR, NGP = 0x9000, 0x9100, 0x9200, 0x9201, 0x9202, 0x9210, 0x9211
ID_LEN, MAX_GROUPS, MAX_CONNS = 256, 200, 8


class Group:
    def __init__(self, gid):
        self.id = gid; self.conns = {}; self.last_addr = None; self.sock = None; self.created = time.time()
        self.acklog = {}; self.pkts = {}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--listen', type=int, default=5000, help='휴대폰이 접속할 UDP 포트')
    ap.add_argument('--to', default='127.0.0.1:9000', help='SRT 를 받을 곳(OBS 등) 주소:포트')
    a = ap.parse_args()
    th, tp = a.to.rsplit(':', 1); target = (th, int(tp))
    ls = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    ls.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8 << 20); ls.bind(('0.0.0.0', a.listen)); ls.setblocking(False)
    sel = selectors.DefaultSelector(); sel.register(ls, selectors.EVENT_READ, None)
    groups = {}; by_addr = {}
    last_clean = last_show = time.time()
    print(f'SRTLA 수신 대기: UDP {a.listen}  →  SRT {a.to}', flush=True)

    def drop(g, why):
        print(f'[끝] 그룹 정리 ({why})', flush=True)
        if g.sock:
            try: sel.unregister(g.sock); g.sock.close()
            except Exception: pass
        for ad in list(g.conns): by_addr.pop(ad, None)
        groups.pop(g.id, None)

    while True:
        for key, _ in sel.select(1.0):
            if key.data is None:
                for _ in range(2000):
                    try: d, addr = ls.recvfrom(1500)
                    except BlockingIOError: break
                    except OSError: break
                    if len(d) < 2: continue
                    t = struct.unpack('>H', d[:2])[0]
                    if len(d) == 2 + ID_LEN and t == REG1:
                        if len(groups) >= MAX_GROUPS or addr in by_addr: ls.sendto(struct.pack('>H', ERR), addr); continue
                        gid = d[2:2 + ID_LEN // 2] + os.urandom(ID_LEN // 2)
                        g = Group(gid); g.last_addr = addr; groups[gid] = g
                        ls.sendto(struct.pack('>H', REG2) + gid, addr); print(f'[새 그룹] {addr[0]}', flush=True); continue
                    if len(d) == 2 + ID_LEN and t == REG2:
                        g = groups.get(d[2:])
                        if g is None: ls.sendto(struct.pack('>H', NGP), addr); continue
                        cur = by_addr.get(addr)
                        if cur is not None and cur is not g: ls.sendto(struct.pack('>H', ERR), addr); continue
                        if cur is None:
                            if len(g.conns) >= MAX_CONNS: ls.sendto(struct.pack('>H', ERR), addr); continue
                            g.conns[addr] = time.time(); by_addr[addr] = g; g.acklog[addr] = []; g.pkts[addr] = 0
                            print(f'[회선 +] {addr[0]}:{addr[1]}  (모두 {len(g.conns)}개)', flush=True)
                        ls.sendto(struct.pack('>H', REG3), addr); g.last_addr = addr; continue
                    g = by_addr.get(addr)
                    if g is None: continue
                    g.conns[addr] = time.time()
                    if t == KEEP: ls.sendto(d, addr); continue
                    if len(d) < 16: continue
                    if g.sock is None:
                        g.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                        g.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4 << 20)
                        g.sock.connect(target); g.sock.setblocking(False); sel.register(g.sock, selectors.EVENT_READ, g)
                    g.last_addr = addr
                    w = struct.unpack('>I', d[:4])[0]
                    if not (w & 0x80000000):
                        g.pkts[addr] = g.pkts.get(addr, 0) + 1
                        lg = g.acklog[addr]; lg.append(w & 0x7fffffff)
                        if len(lg) == 10:
                            ls.sendto(struct.pack('>I', ACK << 16) + struct.pack('>10I', *lg), addr); lg.clear()
                    try: g.sock.send(d)
                    except OSError: drop(g, '받는 곳 오류'); break
            else:
                g = key.data
                for _ in range(2000):
                    try: d = g.sock.recv(1500)
                    except BlockingIOError: break
                    except OSError: drop(g, '받는 곳 닫힘'); break
                    if len(d) < 16: drop(g, 'SRT 끝'); break
                    t = struct.unpack('>H', d[:2])[0]
                    if t == 0x8002:
                        for ad in list(g.conns): ls.sendto(d, ad)
                    elif g.last_addr: ls.sendto(d, g.last_addr)
        now = time.time()
        if now - last_clean >= 3:
            last_clean = now
            for g in list(groups.values()):
                for ad, ts in list(g.conns.items()):
                    if ts + 10 < now:
                        g.conns.pop(ad); by_addr.pop(ad, None); print(f'[회선 -] {ad[0]}:{ad[1]}', flush=True)
                if not g.conns and g.created + 10 < now: drop(g, '회선 없음')
        if now - last_show >= 5:
            for g in groups.values():
                if g.conns:
                    s = last_show; dt = now - s
                    print('  ' + ' · '.join(f'{ad[0]} {g.pkts.get(ad,0)*1.4/dt*8/1000:.1f}Mbps' for ad in g.conns), flush=True)
                    for ad in g.conns: g.pkts[ad] = 0
            last_show = now


if __name__ == '__main__':
    try: main()
    except KeyboardInterrupt: sys.exit(0)
