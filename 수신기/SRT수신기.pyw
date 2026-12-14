# -*- coding: utf-8 -*-
"""SRT 수신기 — PC 에서 켜 두면 휴대폰(SRT 송출기) 송출이 들어오는지 보여 주고, OBS 로 넘겨 줍니다.

 · SRT 묶음 수신(SRTLA): 휴대폰이 여러 회선으로 보낸 것을 합쳐서 일반 SRT 로 OBS 에 전달
 · SRT 중계(일반 Caller): 휴대폰이 보낸 SRT 를 그대로 OBS 로 넘기면서 들어오는 양을 보여 줌

실행: Python 3.11 (PySide6) — 같은 폴더의 SRT수신기_실행.bat
"""
import csv, ctypes, json, os, selectors, shutil, socket, struct, subprocess, sys, threading, time
from collections import deque

from PySide6.QtCore import Qt, QTimer, QRectF, QPointF, Signal
from PySide6.QtGui import QColor, QFont, QFontDatabase, QIcon, QPainter, QPen, QPainterPath, QPixmap, QGuiApplication
from PySide6.QtWidgets import (QApplication, QCheckBox, QComboBox, QFrame, QGridLayout, QHBoxLayout, QLabel, QLineEdit, QMessageBox,
                               QPlainTextEdit, QPushButton, QSpinBox, QVBoxLayout, QWidget,
                               QMenu, QScrollArea, QSystemTrayIcon)

VER = "1.1.2"
KEEP, ACK, REG1, REG2, REG3, ERR, NGP = 0x9000, 0x9100, 0x9200, 0x9201, 0x9202, 0x9210, 0x9211
ID_LEN, MAX_GROUPS, MAX_CONNS = 256, 200, 8
INFO = 0x9F10            # 우리 폰 앱이 보내는 회선 이름·감도
PREVIEW_PORT = 9100
NOWIN = 0x08000000 if os.name == 'nt' else 0
RUN_KEY, RUN_NAME = r'Software\Microsoft\Windows\CurrentVersion\Run', 'SRT수신기'
KIND = {'C': '모바일', 'W': 'Wi-Fi', 'E': 'USB·랜'}

BG, PANEL, PANEL2, LINE = "#0b0e17", "#131827", "#1a2033", "#252d45"
TXT, SUB, OK, WARN, BAD, ACC = "#e8ecf5", "#8a93ab", "#34c759", "#ffb020", "#ff453a", "#ff8a3d"


# ───────────────────────── 수신 핵심 (화면과 따로, 스레드) ─────────────────────────
class Core(threading.Thread):
    def __init__(self, mode, listen, target):
        super().__init__(daemon=True)
        self.mode, self.listen, self.target = mode, listen, target
        self.stop_flag = False
        self.lock = threading.Lock()
        self.links = {}          # addr -> {'bytes','pkts','last'}
        self.total_pkts = 0
        self.up_last = 0.0       # 받는 곳(OBS)에서 마지막으로 소리 온 때
        self.ctrl_seen = 0.0
        self.events = deque(maxlen=200)
        self.info = {}           # addr -> (kind, dbm, bars, rtt)
        self.error = None
        self.ready = threading.Event()

    def ev(self, s):
        self.events.append(time.strftime('%H:%M:%S ') + s)

    def snapshot(self):
        with self.lock:
            return {a: dict(v) for a, v in self.links.items()}, self.total_pkts, self.up_last

    def stop(self):
        self.stop_flag = True

    def count(self, addr, n):
        with self.lock:
            l = self.links.setdefault(addr, {'bytes': 0, 'pkts': 0, 'last': 0.0})
            l['bytes'] += n; l['pkts'] += 1; l['last'] = time.time(); self.total_pkts += 1

    def run(self):
        try:
            self.ls = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            self.ls.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8 << 20)
            self.ls.bind(('0.0.0.0', self.listen)); self.ls.setblocking(False)
        except OSError as e:
            self.error = f'포트 {self.listen} 을 열 수 없어요 ({e.strerror or e})'; self.ready.set(); return
        self.ready.set()
        try:
            self.run_loop()
        except Exception as e:  # 화면은 계속 살려 둠
            self.error = f'수신 중 오류: {e}'
        finally:
            try: self.ls.close()
            except Exception: pass

    # ---- 수신: 같은 포트에서 SRT 묶음(SRTLA)과 일반 SRT 를 알아서 구분 ----
    def run_loop(self):
        ls, target, mode = self.ls, self.target, self.mode
        sel = selectors.DefaultSelector(); sel.register(ls, selectors.EVENT_READ, None)
        groups, by_addr = {}, {}     # SRT 묶음
        up = {}                      # 일반 SRT: addr -> [sock, last]
        last_clean = time.time()

        def forget(ad):
            with self.lock: self.links.pop(ad, None)
            self.info.pop(ad, None)

        def drop(g, why):
            self.ev(f'그룹 정리 ({why})')
            if g['sock']:
                try: sel.unregister(g['sock']); g['sock'].close()
                except Exception: pass
            for ad in list(g['conns']): by_addr.pop(ad, None); forget(ad)
            groups.pop(g['id'], None)

        def drop_plain(ad):
            s = up.pop(ad)[0]
            try: sel.unregister(s); s.close()
            except Exception: pass
            forget(ad)

        def upstream():
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4 << 20)
            s.connect(target); s.setblocking(False); return s

        def from_phone(d, addr):
            if len(d) < 2: return
            t = struct.unpack('>H', d[:2])[0]
            if mode != 'srt' and len(d) == 2 + ID_LEN and t == REG1:
                if len(groups) >= MAX_GROUPS or addr in by_addr: ls.sendto(struct.pack('>H', ERR), addr); return
                gid = d[2:2 + ID_LEN // 2] + os.urandom(ID_LEN // 2)
                groups[gid] = {'id': gid, 'conns': {}, 'last': addr, 'sock': None, 'created': time.time(), 'ack': {}}
                ls.sendto(struct.pack('>H', REG2) + gid, addr); self.ev(f'새 송출 시작 (SRT 묶음) · {addr[0]}'); return
            if mode != 'srt' and len(d) == 2 + ID_LEN and t == REG2:
                g = groups.get(d[2:])
                if g is None: ls.sendto(struct.pack('>H', NGP), addr); return
                cur = by_addr.get(addr)
                if cur is not None and cur is not g: ls.sendto(struct.pack('>H', ERR), addr); return
                if cur is None:
                    if len(g['conns']) >= MAX_CONNS: ls.sendto(struct.pack('>H', ERR), addr); return
                    if addr in up: drop_plain(addr)
                    g['conns'][addr] = time.time(); by_addr[addr] = g; g['ack'][addr] = []
                    self.ev(f'회선 연결 · {addr[0]}:{addr[1]} (모두 {len(g["conns"])}개)')
                ls.sendto(struct.pack('>H', REG3), addr); g['last'] = addr; return
            g = by_addr.get(addr)
            if t == INFO:
                if g is not None:
                    try:
                        k, dbm, bars, rtt = d[2:].decode().split('|')
                        self.info[addr] = (k, int(dbm), int(bars), int(rtt))
                    except ValueError: pass
                return
            if g is None:
                # 일반 SRT: 첫 묶음이 SRT 연결 요청(0x8000)일 때만 받기 시작
                if mode == 'srtla' or len(d) < 16: return
                if addr not in up:
                    if t != 0x8000 or len(up) >= MAX_CONNS: return
                    up[addr] = [upstream(), time.time()]; sel.register(up[addr][0], selectors.EVENT_READ, addr)
                    self.ev(f'송출 시작 (일반 SRT) · {addr[0]}:{addr[1]}')
                up[addr][1] = time.time(); self.count(addr, len(d))
                try: up[addr][0].send(d)
                except OSError: pass
                return
            g['conns'][addr] = time.time()
            if t == KEEP: ls.sendto(d, addr); self.count(addr, 0); return
            if len(d) < 16: return
            if g['sock'] is None:
                g['sock'] = upstream(); sel.register(g['sock'], selectors.EVENT_READ, g)
            g['last'] = addr
            self.count(addr, len(d))
            w = struct.unpack('>I', d[:4])[0]
            if not (w & 0x80000000):
                lg = g['ack'][addr]; lg.append(w & 0x7fffffff)
                if len(lg) == 10:
                    ls.sendto(struct.pack('>I', ACK << 16) + struct.pack('>10I', *lg), addr); lg.clear()
            try: g['sock'].send(d)
            except OSError: pass        # OBS 가 잠깐 꺼져 있어도 계속 받음

        while not self.stop_flag:
            for key, _ in sel.select(0.4):
                if key.data is None:
                    for _ in range(2000):
                        try: d, addr = ls.recvfrom(2048)
                        except (BlockingIOError, OSError): break
                        from_phone(d, addr)
                elif isinstance(key.data, dict):
                    g = key.data
                    for _ in range(2000):
                        try: d = g['sock'].recv(2048)
                        except (BlockingIOError, OSError, AttributeError): break
                        if len(d) < 16: continue
                        self.up_last = time.time()
                        if struct.unpack('>H', d[:2])[0] == 0x8002:
                            for ad in list(g['conns']): ls.sendto(d, ad)
                        elif g['last']: ls.sendto(d, g['last'])
                else:
                    ad = key.data
                    for _ in range(2000):
                        try: d = up[ad][0].recv(2048)
                        except (BlockingIOError, KeyError, OSError): break
                        self.up_last = time.time()
                        try: ls.sendto(d, ad)
                        except OSError: pass
            now = time.time()
            if now - last_clean >= 3:
                last_clean = now
                for g in list(groups.values()):
                    for ad, ts in list(g['conns'].items()):
                        if ts + 10 < now:
                            g['conns'].pop(ad); by_addr.pop(ad, None); self.ev(f'회선 끊김 · {ad[0]}:{ad[1]}'); forget(ad)
                    if not g['conns'] and g['created'] + 10 < now: drop(g, '회선 없음')
                for ad, (_s, ts) in list(up.items()):
                    if ts + 10 < now: drop_plain(ad); self.ev(f'송출 끊김 · {ad[0]}:{ad[1]}')
        for g in list(groups.values()): drop(g, '수신 멈춤')
        for ad in list(up): drop_plain(ad)


# ───────────────────────── 설정 · 자동 실행 · 미리 보기 ─────────────────────────
def app_dir():
    return os.path.dirname(os.path.abspath(sys.executable if getattr(sys, 'frozen', False) else __file__))


def cfg_path():
    return os.path.join(os.environ.get('APPDATA') or os.path.expanduser('~'), 'SRT수신기', 'settings.json')


def load_cfg():
    try:
        with open(cfg_path(), encoding='utf-8') as f: return json.load(f)
    except (OSError, ValueError): return {}


def save_cfg(c):
    try:
        os.makedirs(os.path.dirname(cfg_path()), exist_ok=True)
        with open(cfg_path(), 'w', encoding='utf-8') as f: json.dump(c, f, ensure_ascii=False, indent=1)
    except OSError: pass


def record_dir():
    return os.path.join(os.path.expanduser('~'), 'Documents', 'SRT수신기_기록')


def autostart_cmd():
    if getattr(sys, 'frozen', False): return f'"{sys.executable}" --tray'
    pyw = os.path.join(os.path.dirname(sys.executable), 'pythonw.exe')
    return f'"{pyw}" "{os.path.abspath(__file__)}" --tray'


def set_autostart(on):
    import winreg
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_SET_VALUE) as k:
        if on: winreg.SetValueEx(k, RUN_NAME, 0, winreg.REG_SZ, autostart_cmd())
        else:
            try: winreg.DeleteValue(k, RUN_NAME)
            except FileNotFoundError: pass


def find_ffmpeg():
    for p in (os.path.join(app_dir(), 'ffmpeg.exe'), os.path.join(app_dir(), 'ffmpeg', 'ffmpeg.exe')):
        if os.path.isfile(p): return p
    return shutil.which('ffmpeg')


class Preview(threading.Thread):
    """ffmpeg 이 OBS 대신 받아서 작은 화면 그림(JPEG)을 뽑아 줌"""
    def __init__(self, exe):
        super().__init__(daemon=True); self.exe = exe; self.frame = None; self.at = 0.0; self.stop_flag = False; self.proc = None

    def run(self):
        cmd = [self.exe, '-hide_banner', '-loglevel', 'quiet', '-fflags', 'nobuffer', '-probesize', '500000', '-analyzeduration', '500000',
               '-i', f'srt://127.0.0.1:{PREVIEW_PORT}?mode=listener&latency=500000',
               '-an', '-vf', 'fps=6,scale=384:-2', '-pix_fmt', 'yuvj420p', '-q:v', '7', '-f', 'image2pipe', '-vcodec', 'mjpeg', '-']
        while not self.stop_flag:
            try:
                self.proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stdin=subprocess.DEVNULL, creationflags=NOWIN)
                buf = b''
                while not self.stop_flag:
                    chunk = self.proc.stdout.read1(65536)
                    if not chunk: break
                    buf += chunk
                    end = buf.rfind(b'\xff\xd9')
                    if end >= 0:
                        start = buf.rfind(b'\xff\xd8', 0, end)
                        if start >= 0: self.frame, self.at = buf[start:end + 2], time.time()
                        buf = buf[end + 2:]
            except OSError: pass
            finally: self.kill()
            time.sleep(0.5)

    def kill(self):
        if self.proc and self.proc.poll() is None:
            try: self.proc.kill()
            except OSError: pass

    def stop(self):
        self.stop_flag = True; self.kill()


def app_icon():
    pm = QPixmap(64, 64); pm.fill(Qt.transparent)
    p = QPainter(pm); p.setRenderHint(QPainter.Antialiasing); p.setPen(Qt.NoPen)
    p.setBrush(QColor(ACC)); p.drawRoundedRect(QRectF(4, 4, 56, 56), 14, 14)
    p.setBrush(QColor('#1a0e04'))
    for i, h in enumerate((12, 22, 34)): p.drawRoundedRect(QRectF(16 + i * 12, 49 - h, 8, h), 3, 3)
    p.end(); return QIcon(pm)


# ───────────────────────── 화면 부품 ─────────────────────────
def qss():
    return f"""
    QWidget{{background:{BG};color:{TXT};}}
    QLabel{{background:transparent}}
    QFrame#card{{background:{PANEL};border-radius:12px}}
    QFrame#tile{{background:{PANEL2};border-radius:10px}}
    QLineEdit,QSpinBox,QComboBox{{background:{PANEL2};border:1px solid {LINE};border-radius:8px;padding:7px 9px;color:{TXT}}}
    QComboBox QAbstractItemView{{background:{PANEL2};color:{TXT};selection-background-color:#2c3555;border:1px solid {LINE}}}
    QPushButton{{background:{PANEL2};border:0;border-radius:8px;padding:9px 12px;color:{TXT};font-weight:600}}
    QPushButton:hover{{background:#232b45}}
    QPushButton#go{{background:{ACC};color:#1a0e04}}
    QPushButton#go:hover{{background:#ff9a57}}
    QPushButton#stop{{background:{BAD};color:#fff}}
    QCheckBox{{spacing:8px;color:{SUB};background:transparent}}
    QScrollArea{{background:transparent}}
    QScrollBar:vertical{{background:transparent;width:6px}}
    QScrollBar::handle:vertical{{background:{LINE};border-radius:3px}}
    QScrollBar::add-line:vertical,QScrollBar::sub-line:vertical{{height:0}}
    QLabel#screen{{background:#000;border-radius:10px;color:{SUB}}}
    QPlainTextEdit{{background:{PANEL};border:0;border-radius:10px;color:{SUB};padding:6px}}
    """


class Graph(QWidget):
    def __init__(self):
        super().__init__(); self.setMinimumHeight(86); self.data = deque([0.0] * 60, maxlen=60)

    def push(self, v): self.data.append(v); self.update()

    def paintEvent(self, _):
        p = QPainter(self); p.setRenderHint(QPainter.Antialiasing)
        w, h = self.width(), self.height()
        p.setPen(QPen(QColor(LINE), 1))
        for i in range(1, 4): p.drawLine(0, int(h * i / 4), w, int(h * i / 4))
        mx = max(max(self.data), 1.0) * 1.15
        pts = [QPointF(w * i / (len(self.data) - 1), h - 4 - (h - 10) * v / mx) for i, v in enumerate(self.data)]
        path = QPainterPath(pts[0])
        for q in pts[1:]: path.lineTo(q)
        fill = QPainterPath(path); fill.lineTo(w, h); fill.lineTo(0, h); fill.closeSubpath()
        c = QColor(ACC); c.setAlpha(46); p.fillPath(fill, c)
        p.setPen(QPen(QColor(ACC), 2)); p.drawPath(path)
        p.setPen(QColor(SUB)); p.setFont(QFont(self.font().family(), 8))
        p.drawText(6, 13, f'최대 {mx / 1.15:.1f} Mbps · 지난 60초')


class LinkRow(QWidget):
    def __init__(self):
        super().__init__(); self.setFixedHeight(32)
        self.name = ''; self.sub = ''; self.mbps = 0.0; self.age = 0.0; self.frac = 0.0; self.alive = False; self.bars = -9

    def set(self, name, mbps, age, frac, alive, bars=-9, sub=''):
        self.name, self.mbps, self.age, self.frac, self.alive, self.bars, self.sub = name, mbps, age, frac, alive, bars, sub; self.update()

    def paintEvent(self, _):
        p = QPainter(self); p.setRenderHint(QPainter.Antialiasing)
        w, h = self.width(), self.height()
        x = 0
        if self.bars >= 0:          # 수신 감도 4칸
            p.setPen(Qt.NoPen)
            for i in range(4):
                p.setBrush(QColor((OK if self.bars > 1 else WARN) if i < self.bars else LINE))
                bh = 5 + i * 3; p.drawRoundedRect(QRectF(i * 6, h / 2 + 7 - bh, 4, bh), 1, 1)
            x = 32
        p.setPen(QColor(TXT if self.alive else SUB)); p.setFont(QFont(self.font().family(), 10))
        p.drawText(QRectF(x, 0, 200 - x, h), Qt.AlignVCenter | Qt.AlignLeft, self.name)
        p.setFont(QFont(self.font().family(), 9)); p.setPen(QColor(SUB))
        p.drawText(QRectF(176, 0, 112, h), Qt.AlignVCenter | Qt.AlignRight, self.sub)
        bx = 300; bw = max(20, w - bx - 130)
        p.setBrush(QColor(PANEL2)); p.setPen(Qt.NoPen); p.drawRoundedRect(QRectF(bx, h / 2 - 4, bw, 8), 4, 4)
        if self.alive:
            p.setBrush(QColor(OK)); p.drawRoundedRect(QRectF(bx, h / 2 - 4, max(6, bw * self.frac), 8), 4, 4)
        p.setPen(QColor(TXT if self.alive else SUB)); f = QFont(self.font().family(), 10); f.setBold(True); p.setFont(f)
        p.drawText(QRectF(w - 122, 0, 62, h), Qt.AlignVCenter | Qt.AlignRight, f'{self.mbps:.1f}')
        p.setFont(QFont(self.font().family(), 9)); p.setPen(QColor(SUB))
        p.drawText(QRectF(w - 56, 0, 56, h), Qt.AlignVCenter | Qt.AlignRight, 'Mbps' if self.alive else f'{int(self.age)}초 전')


def tile(title, big):
    f = QFrame(); f.setObjectName('tile'); lay = QVBoxLayout(f); lay.setContentsMargins(14, 10, 14, 11); lay.setSpacing(2)
    a = QLabel(title); a.setStyleSheet(f'color:{SUB};font-size:12px'); b = QLabel(big); b.setStyleSheet('font-size:24px;font-weight:700')
    lay.addWidget(a); lay.addWidget(b); return f, b


class Win(QWidget):
    note = Signal(str)
    ip_done = Signal()

    def __init__(self):
        super().__init__()
        self.cfg = load_cfg(); self.preview = None; self.tray = None; self.rec = None; self.rec_log = None
        self.quitting = False; self.tray_told = False; self.loaded = False
        self.note.connect(self.log_add); self.ip_done.connect(self.refresh_text)
        self.setWindowTitle(f'SRT 수신기 v{VER}'); self.resize(1040, 760); self.setMinimumSize(940, 660); self.setWindowIcon(app_icon())
        self.core = None; self.prev = {}; self.prev_t = 0.0; self.drop_beeped = False; self.was_live = False
        self.pub_ip = ''
        root = QHBoxLayout(self); root.setContentsMargins(18, 18, 18, 18); root.setSpacing(16)

        # 왼쪽: 설정
        left = QFrame(); left.setObjectName('card')
        L = QVBoxLayout(left); L.setContentsMargins(18, 16, 18, 16); L.setSpacing(8)
        t = QLabel('SRT 수신기'); t.setStyleSheet('font-size:20px;font-weight:700'); L.addWidget(t)
        s = QLabel('휴대폰 송출이 들어오는지 보고 OBS 로 넘겨 줘요'); s.setStyleSheet(f'color:{SUB};font-size:12px'); s.setWordWrap(True); L.addWidget(s)
        L.addSpacing(6)
        L.addWidget(self.lab('방식'))
        self.mode = QComboBox(); self.mode.addItems(['자동 (둘 다 받기)', 'SRT 묶음만 (SRTLA)', '일반 SRT 만 (Caller)'])
        self.mode.currentIndexChanged.connect(self.mode_changed); L.addWidget(self.mode)
        L.addWidget(self.lab('휴대폰이 접속할 포트 (UDP)'))
        self.port = QSpinBox(); self.port.setRange(1024, 65535); self.port.setValue(5000); L.addWidget(self.port)
        L.addWidget(self.lab('OBS · vMix 로 넘길 곳'))
        self.target = QLineEdit('127.0.0.1:9000'); self.target.setPlaceholderText('127.0.0.1:9000')
        r0 = QHBoxLayout(); b0 = QPushButton('기본값'); b0.clicked.connect(self.reset_target)
        r0.addWidget(self.target, 1); r0.addWidget(b0); L.addLayout(r0)
        self.btn = QPushButton('수신 시작'); self.btn.setObjectName('go'); self.btn.clicked.connect(self.toggle); L.addWidget(self.btn)
        L.addSpacing(8)
        L.addWidget(self.lab('휴대폰에 넣을 주소'))
        self.addr = QLabel(''); self.addr.setWordWrap(True); self.addr.setTextInteractionFlags(Qt.TextSelectableByMouse); L.addWidget(self.addr)
        r = QHBoxLayout(); b1 = QPushButton('공인 IP 확인'); b1.clicked.connect(self.get_ip); b2 = QPushButton('복사'); b2.clicked.connect(self.copy_addr)
        r.addWidget(b1, 1); r.addWidget(b2); L.addLayout(r)
        b3 = QPushButton('윈도우 방화벽 열기'); b3.clicked.connect(self.open_fw); L.addWidget(b3)
        L.addSpacing(8)
        L.addWidget(self.lab('OBS 미디어 소스 입력'))
        self.obs = QLabel(''); self.obs.setWordWrap(True); self.obs.setTextInteractionFlags(Qt.TextSelectableByMouse)
        self.obs.setStyleSheet(f'color:{TXT};font-size:11.5px'); L.addWidget(self.obs)
        b4 = QPushButton('OBS 주소 복사'); b4.clicked.connect(self.copy_obs); L.addWidget(b4)
        L.addSpacing(8)
        L.addWidget(self.lab('vMix 입력 (Add Input → Stream / SRT)'))
        self.vmix = QLabel(''); self.vmix.setTextInteractionFlags(Qt.TextSelectableByMouse)
        self.vmix.setStyleSheet(f'color:{TXT};font-size:11.5px'); L.addWidget(self.vmix)
        L.addStretch(1)
        sc = QScrollArea(); sc.setWidget(left); sc.setWidgetResizable(True); sc.setFixedWidth(310); sc.setFrameShape(QFrame.NoFrame)
        sc.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff); root.addWidget(sc)

        # 오른쪽: 상태
        right = QVBoxLayout(); right.setSpacing(12); root.addLayout(right, 1)
        self.state = QLabel(''); self.state.setObjectName('state'); self.state.setFixedHeight(66); right.addWidget(self.state)
        tr = QHBoxLayout(); tr.setSpacing(10)
        f1, self.t_total = tile('합계', '0.0 Mbps'); f2, self.t_links = tile('연결된 회선', '0'); f3, self.t_pkt = tile('받은 패킷', '0'); f4, self.t_obs = tile('OBS 응답', '—')
        for f in (f1, f2, f3, f4): tr.addWidget(f, 1)
        right.addLayout(tr)
        card = QFrame(); card.setObjectName('card'); C = QVBoxLayout(card); C.setContentsMargins(16, 12, 16, 12); C.setSpacing(0)
        h = QLabel('회선별'); h.setStyleSheet(f'color:{SUB};font-size:12px'); C.addWidget(h)
        self.rows = [LinkRow() for _ in range(4)]
        for r_ in self.rows: C.addWidget(r_)
        self.none = QLabel('아직 들어온 회선이 없어요'); self.none.setStyleSheet(f'color:{SUB};padding:8px 0'); C.addWidget(self.none)
        right.addWidget(card)
        self.screen_ = QLabel('미리보기: 영상을 기다려요'); self.screen_.setObjectName('screen'); self.screen_.setAlignment(Qt.AlignCenter)
        self.screen_.setFixedHeight(200); self.screen_.hide(); right.addWidget(self.screen_)
        self.graph = Graph(); gc = QFrame(); gc.setObjectName('card'); gl = QVBoxLayout(gc); gl.setContentsMargins(10, 8, 10, 8); gl.addWidget(self.graph); right.addWidget(gc)
        oc = QFrame(); oc.setObjectName('card'); G = QGridLayout(oc); G.setContentsMargins(16, 10, 12, 10); G.setHorizontalSpacing(22); G.setVerticalSpacing(8)
        self.sound = QCheckBox('접속·끊김 알림'); self.auto = QCheckBox('윈도우 켤 때 자동 실행')
        self.tray_on = QCheckBox('창을 닫으면 트레이에 남기'); self.rec_on = QCheckBox('수신 기록 저장')
        self.pre_on = QCheckBox('화면 미리보기 (OBS 대신)')
        for i_, c_ in enumerate((self.sound, self.auto, self.tray_on, self.rec_on, self.pre_on)): G.addWidget(c_, i_ // 3, i_ % 3)
        G.setColumnStretch(3, 1)
        b5 = QPushButton('연결 점검'); b5.clicked.connect(self.check_net); b6 = QPushButton('기록 폴더'); b6.clicked.connect(self.open_records)
        G.addWidget(b5, 0, 4); G.addWidget(b6, 1, 4); right.addWidget(oc)
        self.log = QPlainTextEdit(); self.log.setReadOnly(True); self.log.setMinimumHeight(60); right.addWidget(self.log, 1)

        self.timer = QTimer(self); self.timer.timeout.connect(self.tick); self.timer.start(1000)
        self.ptimer = QTimer(self); self.ptimer.timeout.connect(self.show_frame); self.ptimer.start(160)
        self.load_ui(); self.render_state('idle')
        self.setStyleSheet(qss())
        self.make_tray()

    # ---- 설정 기억 ----
    def load_ui(self):
        c = self.cfg
        self.mode.setCurrentIndex(c.get('mode', 0)); self.port.setValue(c.get('port', 5000)); self.target.setText(c.get('target') or '127.0.0.1:9000')
        self.sound.setChecked(c.get('sound', True)); self.tray_on.setChecked(c.get('tray', False)); self.rec_on.setChecked(c.get('record', True))
        self.auto.setChecked(c.get('auto', False))
        self.loaded = True
        self.port.valueChanged.connect(lambda _: (self.save_ui(), self.refresh_text()))
        self.target.editingFinished.connect(lambda: (self.save_ui(), self.refresh_text()))
        for w_ in (self.sound, self.tray_on, self.rec_on): w_.toggled.connect(lambda _: self.save_ui())
        self.auto.toggled.connect(self.auto_changed); self.pre_on.toggled.connect(self.preview_changed)
        if c.get('auto'):
            try: set_autostart(True)          # 파일을 옮겼어도 자동 실행 경로를 새로 맞춤
            except OSError: pass
        self.refresh_text()

    def save_ui(self):
        if not self.loaded: return
        save_cfg({'mode': self.mode.currentIndex(), 'port': self.port.value(), 'target': self.target.text().strip(), 'sound': self.sound.isChecked(),
                  'tray': self.tray_on.isChecked(), 'record': self.rec_on.isChecked(), 'auto': self.auto.isChecked()})

    def auto_changed(self, on):
        try: set_autostart(on)
        except OSError as e: self.log_add(f'자동 실행을 바꾸지 못했어요 ({e})'); return
        if on: self.tray_on.setChecked(True)
        self.save_ui(); self.log_add('윈도우를 켜면 트레이에서 수신을 시작해요' if on else '자동 실행을 껐어요')

    # ---- 트레이 ----
    def make_tray(self):
        if not QSystemTrayIcon.isSystemTrayAvailable(): return
        self.tray = QSystemTrayIcon(app_icon(), self); m = QMenu(self)
        m.addAction('창 열기', self.show_up); m.addAction('수신 시작 / 멈추기', self.toggle); m.addSeparator(); m.addAction('끝내기', self.quit_all)
        self.tray.setContextMenu(m); self.tray.setToolTip('SRT 수신기')
        self.tray.activated.connect(lambda why: self.show_up() if why in (QSystemTrayIcon.Trigger, QSystemTrayIcon.DoubleClick) else None)
        self.tray.show()

    def show_up(self):
        self.showNormal(); self.raise_(); self.activateWindow()

    def notify(self, text, bad=False):
        if not self.sound.isChecked(): return
        try:
            import winsound; winsound.MessageBeep(winsound.MB_ICONHAND if bad else winsound.MB_ICONASTERISK)
        except Exception: pass
        if self.tray: self.tray.showMessage('SRT 수신기', text, QSystemTrayIcon.Warning if bad else QSystemTrayIcon.Information, 5000)

    # ---- 미리보기 ----
    def preview_changed(self, on):
        if on and not find_ffmpeg():
            QMessageBox.information(self, 'SRT 수신기', '미리보기에는 ffmpeg.exe 가 필요해요.\n이 프로그램과 같은 폴더에 ffmpeg.exe 를 넣어 주세요.')
            self.pre_on.setChecked(False); return
        self.screen_.setVisible(on)
        if self.core is not None:            # 받는 중이면 새 설정으로 다시 시작
            self.toggle(); self.toggle()
        self.log_add('미리보기를 켰어요 (이 동안 OBS 로는 안 넘어가요)' if on else '미리보기를 껐어요')

    def show_frame(self):
        pv = self.preview
        if pv is None or not self.isVisible(): return
        if pv.frame and time.time() - pv.at < 3:
            pm = QPixmap()
            if pm.loadFromData(pv.frame): self.screen_.setPixmap(pm.scaled(self.screen_.width(), self.screen_.height() - 8, Qt.KeepAspectRatio, Qt.SmoothTransformation))
        else: self.screen_.setText('미리보기: 영상을 기다려요')

    # ---- 기록 ----
    def start_record(self):
        if not self.rec_on.isChecked(): return
        try:
            os.makedirs(record_dir(), exist_ok=True); base = os.path.join(record_dir(), time.strftime('%Y-%m-%d_%H%M%S'))
            self.rec = open(base + '.csv', 'w', newline='', encoding='utf-8-sig'); self.rec_log = open(base + '.log', 'w', encoding='utf-8')
            csv.writer(self.rec).writerow(['시각', '합계 Mbps', '회선 수', 'OBS 응답', '회선별'])
        except OSError as e: self.log_add(f'기록 파일을 못 만들었어요 ({e})')

    def stop_record(self):
        for f in (self.rec, self.rec_log):
            if f: f.close()
        self.rec = self.rec_log = None

    def open_records(self):
        os.makedirs(record_dir(), exist_ok=True); os.startfile(record_dir())

    # ---- 연결 점검 ----
    def check_net(self):
        port, running = self.port.value(), self.core is not None
        def work():
            say = self.note.emit
            say(f'── 연결 점검 (UDP {port}) ──')
            if running: say('① 포트: 열려 있고 기다리는 중')
            else:
                s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                try: s.bind(('0.0.0.0', port)); say('① 포트: 쓸 수 있어요 (수신 시작을 눌러 주세요)')
                except OSError: say('① 포트: 다른 프로그램이 쓰고 있어요')
                finally: s.close()
            try: r = subprocess.run(['netsh', 'advfirewall', 'firewall', 'show', 'rule', f'name=SRT수신기 UDP {port}'], capture_output=True, creationflags=NOWIN, timeout=15).returncode
            except (OSError, subprocess.SubprocessError): r = 1
            say('② 방화벽: 허용 규칙 있음' if r == 0 else '② 방화벽: 이 프로그램이 만든 규칙이 없어요 → [윈도우 방화벽 열기]')
            ips = self.local_ips(); pub = self.fetch_ip()
            if not pub: say('③ 인터넷 주소를 못 알아냈어요')
            elif pub in ips: say(f'③ 이 PC 가 공인 IP {pub} 를 직접 써요 → 포트포워딩 필요 없음')
            else: say(f'③ 공유기 뒤에 있어요 → 공유기에서 UDP {port} 를 {ips[0] if ips else "이 PC"} 로 넘겨야 해요')
            say('④ 마지막 확인은 휴대폰을 LTE 로 두고 송출해 보는 것이에요')
        threading.Thread(target=work, daemon=True).start()

    def lab(self, s):
        l = QLabel(s); l.setStyleSheet(f'color:{SUB};font-size:12px;margin-top:4px'); return l

    # ---- 동작 ----
    def mode_changed(self):
        self.save_ui()
        if hasattr(self, 'obs'): self.refresh_text()

    def local_ips(self):
        ips = []
        try:
            for a in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
                ip = a[4][0]
                if not ip.startswith('127.') and not ip.startswith('169.254.') and ip not in ips: ips.append(ip)
        except OSError: pass
        return ips

    def refresh_text(self):
        port = self.port.value(); ips = self.local_ips()
        lines = [f'사내망: {ips[0]}:{port}' if ips else '사내망 주소를 못 찾았어요']
        if self.pub_ip: lines.insert(0, f'밖에서: {self.pub_ip}:{port}')
        self.addr.setText('\n'.join(lines))
        host, _, tp = self.target.text().strip().rpartition(':')
        self.obs.setText(f'srt://127.0.0.1:{tp or "9000"}?mode=listener&latency=2000000')
        self.vmix.setText(f'Stream Type: SRT (Listener)\nPort: {tp or "9000"}  ·  Latency: 2000')

    def reset_target(self):
        self.target.setText('127.0.0.1:9000'); self.save_ui(); self.refresh_text()
        if self.core is not None: self.toggle(); self.toggle()   # 받는 중이면 새 주소로 다시 시작

    def parse_target(self):
        host, _, p = self.target.text().strip().rpartition(':')
        return (host or '127.0.0.1', int(p))

    def toggle(self):
        if self.core:
            self.core.stop(); self.core.join(2); self.core = None
            if self.preview: self.preview.stop(); self.preview = None
            self.stop_record(); self.btn.setText('수신 시작'); self.btn.setObjectName('go'); self.restyle()
            self.render_state('idle'); self.log_add('수신을 멈췄어요'); return
        try: tgt = self.parse_target()
        except ValueError: QMessageBox.warning(self, 'SRT 수신기', 'OBS 로 넘길 곳은 "127.0.0.1:9000" 처럼 써 주세요'); return
        if self.pre_on.isChecked(): tgt = ('127.0.0.1', PREVIEW_PORT)
        c = Core(('auto', 'srtla', 'srt')[self.mode.currentIndex()], self.port.value(), tgt); c.start(); c.ready.wait(2)
        if c.error: QMessageBox.warning(self, 'SRT 수신기', c.error); return
        if self.pre_on.isChecked(): self.preview = Preview(find_ffmpeg()); self.preview.start()
        self.start_record()
        self.core = c; self.prev = {}; self.prev_t = time.time(); self.was_live = False
        self.btn.setText('수신 멈추기'); self.btn.setObjectName('stop'); self.restyle(); self.render_state('wait')
        self.log_add(f'UDP {self.port.value()} 에서 기다려요 → {tgt[0]}:{tgt[1]}'); self.refresh_text()

    def restyle(self):
        self.btn.style().unpolish(self.btn); self.btn.style().polish(self.btn)

    def render_state(self, st, extra=''):
        m = {'idle': (SUB, '●  멈춰 있어요', '수신 시작을 누르세요'), 'wait': (WARN, '●  기다리는 중', '휴대폰에서 송출을 시작하세요'),
             'live': (OK, '●  수신 중', extra), 'lost': (BAD, '●  끊김', extra)}[st]
        self.state.setText(f'<span style="color:{m[0]};font-size:22px;font-weight:700">{m[1]}</span>&nbsp;&nbsp;<span style="color:{SUB};font-size:13px">{m[2]}</span>')
        self.state.setStyleSheet(f'background:{PANEL};border-radius:12px;padding:0 20px')

    def log_add(self, s): self.log_raw(time.strftime('%H:%M:%S ') + s)

    def log_raw(self, line):
        self.log.appendPlainText(line)
        if self.rec_log: self.rec_log.write(line + '\n'); self.rec_log.flush()

    def tick(self):
        c = self.core
        if c is None:
            self.t_total.setText('0.0 Mbps'); self.t_links.setText('0'); self.t_obs.setText('—')
            for r in self.rows: r.hide()
            self.none.show(); return
        while c.events:
            self.log_raw(c.events.popleft())
        if c.error: self.log_add(c.error); c.error = None
        links, pk, up = c.snapshot(); now = time.time(); dt = max(now - self.prev_t, 0.5)
        total = 0.0; alive = 0; items = []
        for ad, v in links.items():
            pb = self.prev.get(ad, 0); mbps = (v['bytes'] - pb) * 8 / dt / 1e6
            age = now - v['last']; live = age < 3
            if live: alive += 1; total += mbps
            items.append((ad, mbps if live else 0.0, age, live))
        self.prev = {ad: v['bytes'] for ad, v in links.items()}; self.prev_t = now
        items.sort(key=lambda x: x[0])
        mx = max([i[1] for i in items] + [0.5])
        for i, r in enumerate(self.rows):
            if i < len(items):
                ad, mb, age, live = items[i]; inf = c.info.get(ad)
                if inf:
                    k, dbm, bars, rtt = inf
                    sub = ' · '.join(x for x in ('유선' if k == 'E' else (f'{dbm}dBm' if dbm else ''), f'{rtt}ms' if rtt > 0 else '') if x)
                    r.set(KIND.get(k, k), mb, age, mb / mx, live, bars, sub)
                else: r.set(f'{i + 1}번 회선 · {ad[0]}', mb, age, mb / mx, live)
                r.show()
            else: r.hide()
        self.none.setVisible(not items)
        self.t_total.setText(f'{total:.1f} Mbps'); self.t_links.setText(str(alive)); self.t_pkt.setText(f'{pk:,}')
        obs_ok = up and now - up < 5
        self.t_obs.setText('연결됨' if obs_ok else ('응답 없음' if links else '—'))
        self.t_obs.setStyleSheet(f'font-size:24px;font-weight:700;color:{OK if obs_ok else (BAD if links else TXT)}')
        self.graph.push(total)
        if self.rec:
            detail = '; '.join(f"{KIND.get(c.info[ad][0], ad[0]) if ad in c.info else ad[0]} {mb:.2f}" for ad, mb, _a, _l in items)
            csv.writer(self.rec).writerow([time.strftime('%H:%M:%S'), f'{total:.2f}', alive, 'O' if obs_ok else 'X', detail]); self.rec.flush()
        if self.tray: self.tray.setToolTip(f'SRT 수신기 · {total:.1f} Mbps · 회선 {alive}개')
        if alive > 0 and total > 0.01:
            self.render_state('live', f'{total:.1f} Mbps · 회선 {alive}개' + ('' if obs_ok else ' · OBS 응답 없음 (OBS 미디어 소스 확인)'))
            if not self.was_live: self.log_add('휴대폰이 접속했어요'); self.notify('휴대폰 송출이 들어와요')
            elif self.drop_beeped: self.log_add('다시 들어와요'); self.notify('송출이 다시 들어와요')
            self.was_live = True; self.drop_beeped = False
        elif self.was_live:
            self.render_state('lost', '데이터가 안 들어와요')
            if not self.drop_beeped:
                self.drop_beeped = True; self.log_add('송출이 끊겼어요'); self.notify('송출이 끊겼어요', True)
        else:
            self.render_state('wait')

    # ---- 도우미 ----
    def fetch_ip(self):
        try:
            import urllib.request
            self.pub_ip = urllib.request.urlopen(urllib.request.Request('https://api.ipify.org', headers={'User-Agent': 'srt-receiver'}), timeout=6).read().decode().strip()
            self.ip_done.emit(); return self.pub_ip
        except Exception: return ''

    def get_ip(self):
        def work():
            ip = self.fetch_ip(); self.note.emit(f'공인 IP {ip}' if ip else '공인 IP 를 못 알아냈어요')
        threading.Thread(target=work, daemon=True).start()

    def copy_addr(self):
        port = self.port.value(); ips = self.local_ips(); a = f'{self.pub_ip or (ips[0] if ips else "")}:{port}'
        QGuiApplication.clipboard().setText(a); self.log_add(f'복사: {a}')

    def copy_obs(self): QGuiApplication.clipboard().setText(self.obs.text()); self.log_add('OBS 주소를 복사했어요')

    def open_fw(self):
        port = self.port.value()
        if QMessageBox.question(self, 'SRT 수신기', f'윈도우 방화벽에서 UDP {port} 번 들어오는 것을 허용할까요?\n(관리자 허용 창이 한 번 떠요)') != QMessageBox.Yes: return
        args = f'advfirewall firewall add rule name="SRT수신기 UDP {port}" dir=in action=allow protocol=UDP localport={port}'
        r = ctypes.windll.shell32.ShellExecuteW(None, 'runas', 'netsh', args, None, 0)
        self.log_add('방화벽 허용을 요청했어요' if r > 32 else '방화벽 허용이 취소됐어요')

    def shutdown(self):
        if self.preview: self.preview.stop()
        if self.core: self.core.stop()
        self.stop_record(); self.save_ui()
        if self.tray: self.tray.hide()

    def quit_all(self):
        self.quitting = True; self.shutdown(); QApplication.quit()

    def closeEvent(self, e):
        if not self.quitting and self.tray and self.tray_on.isChecked():
            e.ignore(); self.hide()
            if not self.tray_told:
                self.tray_told = True; self.tray.showMessage('SRT 수신기', '트레이에서 계속 받아요. 끝내려면 아이콘을 오른쪽 클릭', app_icon(), 4000)
            return
        self.shutdown(); e.accept(); QApplication.quit()


def main():
    app = QApplication(sys.argv)
    fams = QFontDatabase.families()
    app.setFont(QFont('Pretendard' if 'Pretendard' in fams else 'Malgun Gothic', 10))
    app.setQuitOnLastWindowClosed(False)
    w = Win()
    if not ('--tray' in sys.argv and w.tray is not None): w.show()
    if '--auto' in sys.argv or '--tray' in sys.argv: QTimer.singleShot(300, w.toggle)
    if '--shot' in sys.argv:  # 시험용: 화면 그림 저장
        i = sys.argv.index('--shot'); QTimer.singleShot(int(sys.argv[i + 2]) if len(sys.argv) > i + 2 else 3000,
                                                        lambda: (w.grab().save(sys.argv[i + 1]), w.quit_all()))
    sys.exit(app.exec())


if __name__ == '__main__':
    main()
