"""DoorWatch desktop console. Tk owns all widgets; one asyncio loop owns the receiver."""

import asyncio
import json
import os
import queue
import subprocess
import sys
import tempfile
import threading
import tkinter as tk
from pathlib import Path
from tkinter import filedialog, messagebox, ttk

from .agent import MODES, request_mode, run_agent
from .config import AgentConfig

BACKGROUND = "#0e1722"
PANEL = "#172635"
BUTTON = "#263b4f"
TEXT = "#f3f7fc"
MUTED = "#b7c8da"
MINT = "#62edc8"
GOLD = "#ffd378"
ALERT = "#ff9191"
FONT = "Apple SD Gothic Neo" if sys.platform == "darwin" else "맑은 고딕"
PREFS = ("apply", "auto_update", "start_server")
CHECK_INTERVAL = 4 * 60 * 60 * 1000


def preferences(path: Path):
    try:
        data = json.loads(path.read_text("utf-8"))
    except (OSError, ValueError):
        data = {}
    return {key: isinstance(data, dict) and data.get(key) is True for key in PREFS}


def write_private(path, text, validate=None):
    """Never overwrite a working connection with an invalid edit."""
    with tempfile.NamedTemporaryFile(
        "w", dir=path.parent, encoding="utf-8", delete=False
    ) as f:
        temp = Path(f.name)
        try:
            f.write(text)
            f.close()
            if validate:
                validate(temp)
            temp.replace(path)
        finally:
            f.close()
            temp.unlink(missing_ok=True)


def agent_settings(path):
    config = AgentConfig.load(path)
    ca = str((path.parent / config.ca_file).resolve()) if config.ca_file else ""
    return {
        "url": config.url,
        "token": config.token,
        "space": str(config.space),
        "ca_file": ca,
    }


def save_agent(path, fields):
    try:
        space = int(fields["space"])
    except ValueError:
        raise ValueError("macOS 데스크탑 번호는 1~9의 정수여야 합니다.") from None
    data = {
        "url": fields["url"].strip(),
        "token": fields["token"].strip(),
        "space": space,
    }
    if ca := fields["ca_file"].strip():
        if not Path(ca).is_file():
            raise ValueError("CA 인증서 파일이 있는지 확인하세요.")
        data["ca_file"] = str(Path(ca).resolve())
    text = "".join(
        f"{k} = {json.dumps(v, ensure_ascii=False)}\n" for k, v in data.items()
    )
    write_private(path, text, AgentConfig.load)


def describe(state):
    if state is None:
        return "연결 대기", MUTED, "방문 카메라 확인 대기", "토스 프론트 확인 대기"
    status = state["status"]
    armed = state.get("armed", True)
    title, color = ("경계 중", MINT) if armed else ("경계 해제", GOLD)
    if status == "person" and armed:
        title = {"door": "문 움직임", "gap": "문틈 변화"}.get(
            state.get("reason"), "사람 감지"
        )
        color = ALERT
    camera = {"offline": "연결 끊김", "starting": "준비 중"}.get(status, "정상")
    if status == "offline":
        color = ALERT
    front = "연결 안 됨"
    if state.get("front_online"):
        front = "얼굴 미등록"
        if state.get("registered"):
            present = state.get("presence")
            front = (
                "본인 확인"
                if present is True
                else "미인식"
                if present is False
                else "연결됨"
            )
    return title, color, f"방문 카메라  ·  {camera}", f"토스 프론트  ·  {front}"


def open_file(path, *, edit=False):
    if sys.platform == "win32":
        if edit:
            editor = Path(os.environ["SystemRoot"]) / "System32" / "notepad.exe"
            subprocess.Popen([str(editor), str(path)])
        else:
            os.startfile(path)
    else:
        subprocess.Popen(["/usr/bin/open", *(["-t"] if edit else []), str(path)])


class Jobs:
    """Route results back to Tk without calling Tcl from a worker thread."""

    def __init__(self):
        self.events = queue.SimpleQueue()
        self.loop = asyncio.new_event_loop()
        self.worker = threading.Thread(target=self._run, daemon=True)
        self.worker.start()

    def _run(self):
        try:
            self.loop.run_forever()
        finally:
            tasks = asyncio.all_tasks(self.loop)
            for task in tasks:
                task.cancel()
            if tasks:
                self.loop.run_until_complete(
                    asyncio.gather(*tasks, return_exceptions=True)
                )
            self.loop.close()

    def close(self):
        self.loop.call_soon_threadsafe(self.loop.stop)
        self.worker.join(timeout=1)

    def submit(self, operation, done, failed):
        async def run():
            try:
                result = await operation
            except (ValueError, RuntimeError) as exc:
                self.events.put((failed, str(exc)))
            except Exception:  # noqa: BLE001 - never display credentials from OS/network errors
                self.events.put(
                    (failed, "처리하지 못했습니다. 설정과 권한을 확인하세요.")
                )
            else:
                self.events.put((done, result))

        return asyncio.run_coroutine_threadsafe(run(), self.loop)

    def drain(self):
        while not self.events.empty():
            callback, result = self.events.get_nowait()
            callback(result)


class App:
    def __init__(self, root, folder, version, server, updates):
        self.root = root
        self.folder = folder
        self.agent_path = folder / "agent.toml"
        self.pref_path = folder / "desktop.json"
        self.updates = updates
        self.server = server
        self.jobs = Jobs()
        self.config = self.receiver = self.state = self.release = None
        self.receiver_id = 0
        self.mode_busy = self.server_busy = self.update_busy = False
        self.installing = self.closing = self.destroyed = False
        self.prefs = {
            k: tk.BooleanVar(root, value=v)
            for k, v in preferences(self.pref_path).items()
        }
        self.window(version)
        self.control_page()
        self.settings_page()
        self.server_page()
        self.update_page(version)
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.poll()
        self.restart_flag = folder / "restart-local-server"
        restore = self.restart_flag.is_file()
        if restore:
            self.restart_flag.unlink(missing_ok=True)
        if restore or self.prefs["start_server"].get():
            self.toggle_server()
        elif self.agent_path.is_file():
            self.load_connection()
        else:
            self.tabs.select(self.settings)
        if self.rolled_back:
            self.tabs.select(self.update)
        root.after(1500, self.auto_update)

    def window(self, version):
        root = self.root
        root.title("DoorWatch")
        root.configure(bg=BACKGROUND)
        icon = Path(__file__).with_name("doorwatch.png")
        if not icon.exists():
            icon = (
                Path(__file__).resolve().parent.parent / "packaging" / "doorwatch.png"
            )
        if icon.is_file():
            self.icon = tk.PhotoImage(file=str(icon))
            root.iconphoto(True, self.icon)
        style = ttk.Style(root)
        style.theme_use("clam")
        style.configure(".", font=(FONT, 10), foreground=TEXT, background=PANEL)
        style.configure("TNotebook", background=BACKGROUND, borderwidth=0, tabmargins=0)
        style.configure("TNotebook.Tab", padding=(13, 9), borderwidth=0)
        style.map(
            "TNotebook.Tab",
            background=[("selected", PANEL), ("!selected", BACKGROUND)],
            foreground=[("selected", MINT), ("!selected", MUTED)],
        )
        style.configure(
            "TButton",
            padding=(12, 9),
            borderwidth=0,
            background=BUTTON,
            font=(FONT, 10, "bold"),
            focuscolor=MINT,
        )
        style.map(
            "TButton",
            foreground=[("disabled", MUTED)],
            background=[("disabled", BUTTON), ("active", "#385672")],
        )
        style.configure("Accent.TButton", background=MINT, foreground=BACKGROUND)
        style.map(
            "Accent.TButton", background=[("disabled", BUTTON), ("active", "#9cffe3")]
        )
        style.configure(
            "TEntry",
            padding=6,
            fieldbackground=BACKGROUND,
            bordercolor=BUTTON,
            lightcolor=BUTTON,
            darkcolor=BUTTON,
        )
        style.map("TEntry", fieldbackground=[("readonly", BACKGROUND)])
        style.map(
            "TCheckbutton",
            background=[("active", PANEL)],
            indicatorbackground=[("selected", MINT)],
        )
        top = tk.Frame(root, bg=BACKGROUND)
        top.pack(fill="x", padx=22, pady=(16, 13))
        self.label(top, "DoorWatch", TEXT, 18, True).pack(side="left")
        self.label(top, f"v{version}").pack(side="left", padx=10, pady=(5, 0))
        self.link = self.label(top, "연결 설정 필요", GOLD)
        self.link.pack(side="right")
        self.tabs = ttk.Notebook(root)
        self.tabs.pack(fill="both", expand=True, padx=20, pady=(0, 18))
        self.control, self.settings, self.local, self.update = [
            tk.Frame(self.tabs, bg=PANEL, padx=22, pady=19) for _ in range(4)
        ]
        for page, name in zip(
            (self.control, self.settings, self.local, self.update),
            ("경계 제어", "PC 연결", "로컬 서버", "업데이트"),
            strict=True,
        ):
            self.tabs.add(page, text=name)
        root.minsize(560, 410)

    def label(self, parent, text, color=MUTED, size=10, bold=False):
        return tk.Label(
            parent,
            text=text,
            font=(FONT, size, "bold" if bold else "normal"),
            fg=color,
            bg=parent["bg"],
            anchor="w",
            justify="left",
            wraplength=500,
        )

    def line(self, parent, text, color=MUTED, size=10, bold=False, margin=6):
        label = self.label(parent, text, color, size, bold)
        label.pack(fill="x", pady=(0, margin))
        return label

    def row(self, parent, margin=12):
        row = tk.Frame(parent, bg=PANEL)
        row.pack(fill="x", pady=(0, margin))
        return row

    def button(self, row, title, click, primary=False, stretch=False):
        button = ttk.Button(
            row,
            text=title,
            command=click,
            style="Accent.TButton" if primary else "TButton",
        )
        button.pack(side="left", fill="x", expand=stretch, padx=(0, 6))
        return button

    def option(self, parent, key, text):
        ttk.Checkbutton(
            parent,
            text=text,
            variable=self.prefs[key],
            command=lambda: self.save_pref(key),
        ).pack(anchor="w", pady=(0, 8))

    def poll(self):
        try:
            self.jobs.drain()
        finally:
            if not self.destroyed:
                self.root.after(90, self.poll)

    def save_pref(self, key):
        try:
            write_private(
                self.pref_path, json.dumps({k: v.get() for k, v in self.prefs.items()})
            )
        except OSError:
            value = self.prefs[key]
            value.set(not value.get())
            messagebox.showerror(
                "저장 실패", "설정 폴더의 쓰기 권한을 확인하세요.", parent=self.root
            )
            return
        if key == "apply" and self.config:
            self.connect()
        if key == "auto_update" and self.prefs[key].get():
            self.check(automatic=True)

    def control_page(self):
        page = self.control
        self.headline = self.line(page, "연결 대기", MUTED, 24, True)
        row = self.row(page, 23)
        self.camera = self.label(row, "방문 카메라 확인 대기")
        self.camera.pack(side="left")
        self.front = self.label(row, "토스 프론트 확인 대기")
        self.front.pack(side="left", padx=28)
        self.line(page, "전체 기기의 경계 모드", TEXT, 11, True)
        row = self.row(page)
        self.modes = {
            mode: self.button(row, label, lambda m=mode: self.mode(m), stretch=True)
            for mode, label in {**MODES, "auto": "얼굴 자동"}.items()
        }
        self.notice = self.line(
            page, "PC 연결 탭에서 서버 주소와 연결 코드를 설정하세요.", margin=22
        )
        self.option(page, "apply", "이 PC에서 화면 전환과 시스템 알림 사용")
        self.line(
            page, "끄면 상태만 표시합니다. 방문 경보가 있을 때만 화면이 바뀝니다."
        )
        self.render(None)

    def render(self, state):
        self.state = state
        text, color, camera, front = describe(state)
        self.headline.config(text=text, fg=color)
        self.camera.config(
            text=camera, fg=ALERT if (state or {}).get("status") == "offline" else MUTED
        )
        self.front.config(text=front)
        if self.config:
            self.link.config(
                text="●  서버 연결됨" if state else "○  연결 대기",
                fg=MINT if state else GOLD,
            )
        mode = (state or {}).get("mode")
        for key, button in self.modes.items():
            button.configure(
                style="Accent.TButton" if key == mode else "TButton",
                state="normal" if mode and not self.mode_busy else "disabled",
            )
        if state and not self.mode_busy:
            tip = "얼굴 자동을 선택할 때까지 수동 설정을 유지합니다."
            if not mode:
                tip = "서버를 업데이트하면 경계 모드를 바꿀 수 있습니다."
            elif mode == "auto":
                tip = (
                    "등록된 얼굴이 5초간 보이지 않으면 해제합니다."
                    if state.get("presence") is not None
                    else "얼굴 확인 대기 중에는 기존 경계 상태를 유지합니다."
                )
            self.notice.config(text=tip, fg=MUTED)

    def mode(self, mode):
        if not self.config or self.mode_busy or not self.state:
            return
        self.mode_busy = True
        self.render(self.state)
        self.notice.config(text="서버에 적용 중…", fg=MUTED)
        current = self.receiver_id

        def finish(error=None):
            if current == self.receiver_id:
                self.mode_busy = False
                self.render(self.state)
                if error:
                    self.notice.config(text=error, fg=ALERT)

        self.jobs.submit(request_mode(self.config, mode), lambda _: finish(), finish)

    def connect(self):
        if self.receiver:
            self.receiver.cancel()
        self.receiver_id += 1
        current = self.receiver_id
        self.mode_busy = False
        self.render(None)
        self.notice.config(text="서버에 연결하는 중…", fg=MUTED)

        def show(state):
            if self.receiver_id == current:
                self.render(state)
                if not state:
                    self.notice.config(
                        text="연결이 끊어졌습니다. 다시 연결하는 중…", fg=GOLD
                    )

        def report(state):
            self.jobs.events.put((show, state))

        def failed(error):
            if self.receiver_id == current:
                self.render(None)
                self.notice.config(text=error, fg=ALERT)

        stream = run_agent(
            self.config, apply=self.prefs["apply"].get(), on_state=report
        )
        self.receiver = self.jobs.submit(stream, show, failed)

    def settings_page(self):
        page = self.settings
        self.line(page, "PC 수신기", TEXT, 15, True)
        self.line(
            page, "서버에서 만든 agent.toml을 불러오거나 직접 입력하세요.", margin=15
        )
        self.fields = {}
        for key, name, value in (
            ("url", "서버 주소", "ws://127.0.0.1:8765/ws"),
            ("token", "연결 코드", ""),
            ("space", "Mac 데스크탑", "1"),
            ("ca_file", "CA 파일 (선택)", ""),
        ):
            row = self.row(page, 8)
            label = self.label(row, name, TEXT)
            label.configure(width=14)
            label.pack(side="left")
            self.fields[key] = var = tk.StringVar(self.root, value=value)
            ttk.Entry(
                row, textvariable=var, show="●" if key == "token" else "", width=38
            ).pack(side="left", fill="x", expand=True)
        self.line(
            page, "같은 PC 밖에서는 암호화된 wss:// 연결을 권장합니다.", margin=13
        )
        row = self.row(page)
        self.button(row, "저장하고 연결", self.save_connection, primary=True)
        self.button(row, "agent.toml 불러오기", self.choose)
        self.saved = self.line(page, "")

    def choose(self):
        path = filedialog.askopenfilename(
            parent=self.root,
            title="PC 수신기 설정 불러오기",
            filetypes=[("agent.toml", "*.toml")],
        )
        if path:
            self.load_connection(Path(path))

    def load_connection(self, imported=None):
        path = imported or self.agent_path
        try:
            fields = agent_settings(path)
        except (ValueError, OSError):
            self.tabs.select(self.settings)
            self.saved.config(
                text="agent.toml의 주소와 연결 코드를 확인하세요.", fg=ALERT
            )
            return
        for key, value in fields.items():
            self.fields[key].set(value)
        if imported:
            self.saved.config(text="설정을 불러왔습니다. 확인 후 저장하세요.", fg=MINT)
        else:
            self.config = AgentConfig(
                fields["url"],
                fields["token"],
                int(fields["space"]),
                fields["ca_file"] or None,
            )
            self.connect()

    def save_connection(self):
        try:
            save_agent(self.agent_path, {k: v.get() for k, v in self.fields.items()})
        except ValueError as exc:
            self.saved.config(text=str(exc), fg=ALERT)
            return
        except OSError:
            self.saved.config(text="설정 폴더와 인증서 경로를 확인하세요.", fg=ALERT)
            return
        self.saved.config(text="설정을 저장했습니다.", fg=MINT)
        self.load_connection()
        self.tabs.select(self.control)

    def server_page(self):
        page = self.local
        self.line(page, "이 PC에서 서버 실행", TEXT, 15, True)
        self.line(
            page,
            "카메라를 연결할 PC에서만 필요합니다. 기존 서버가 있다면 PC 연결 탭을 이용하세요.",
            margin=15,
        )
        row = self.row(page)
        self.toggle = self.button(row, "서버 시작", self.toggle_server, primary=True)
        self.setup = self.button(row, "server.toml 편집", self.setup_server)
        self.button(row, "설정 폴더", self.open_folder)
        self.option(page, "start_server", "앱 실행 시 로컬 서버 시작")
        self.server_status = self.line(
            page,
            "처음 설정할 때는 server.toml에 카메라 주소와 계정을 입력하세요.",
            margin=17,
        )
        self.line(page, "토스 프론트 2 연결", TEXT, 11, True)
        row = self.row(page)
        self.pair = self.button(row, "연결 코드 복사", self.copy_code)
        self.line(
            page,
            "프론트의 인프라 제어 → DoorWatch에 붙여 넣으세요. 처음 코드를 만든 후에는 서버를 다시 시작하세요.",
        )

    def open_folder(self):
        try:
            open_file(self.folder)
        except OSError:
            self.server_status.config(text="설정 폴더를 열 수 없습니다.", fg=ALERT)

    def server_action(self, action, done):
        if self.server_busy:
            return
        self.server_busy = True
        for button in (self.toggle, self.setup, self.pair):
            button.configure(state="disabled")
        self.server_status.config(text="처리 중…", fg=MUTED)

        def finish(value, error=False):
            self.server_busy = False
            for button in (self.toggle, self.setup, self.pair):
                button.configure(state="normal")
            self.toggle.configure(
                text="서버 중지" if self.server.running else "서버 시작"
            )
            if error:
                self.server_status.config(text=value, fg=ALERT)
                if self.config is None and self.agent_path.is_file():
                    self.load_connection()
                if not self.rolled_back:
                    self.tabs.select(self.local)
            else:
                done(value)

        self.jobs.submit(
            asyncio.to_thread(action), finish, lambda message: finish(message, True)
        )

    def setup_server(self):
        def edit(path):
            if not self.config:
                self.load_connection()
            try:
                open_file(path, edit=True)
                self.server_status.config(
                    text="저장 후 서버를 시작하거나 다시 시작하세요.", fg=MINT
                )
            except OSError:
                self.server_status.config(
                    text="설정 폴더에서 server.toml을 열어 주세요.", fg=GOLD
                )

        self.server_action(self.server.setup, edit)

    def toggle_server(self):
        def done(_):
            if self.server.running:
                self.load_connection()
            self.server_status.config(
                text="로컬 서버 실행 중" if self.server.running else "로컬 서버 중지됨",
                fg=MINT,
            )

        self.server_action(
            self.server.stop if self.server.running else self.server.start, done
        )

    def copy_code(self):
        def copy(code):
            self.root.clipboard_clear()
            self.root.clipboard_append(code)
            self.server_status.config(
                text="연결 코드를 복사했습니다. 다른 사람과 공유하지 마세요.", fg=MINT
            )

        self.server_action(self.server.pair, copy)

    def update_page(self, version):
        page = self.update
        self.line(page, f"DoorWatch   {version}", TEXT, 15, True)
        self.line(
            page,
            "GitHub의 최신 릴리스를 확인하고 설치하면 앱이 다시 열립니다.",
            margin=13,
        )
        row = self.row(page)
        self.check_button = self.button(row, "업데이트 확인", self.check, primary=True)
        self.install_button = self.button(row, "설치하고 다시 시작", self.install)
        self.install_button.configure(state="disabled")
        self.option(
            page, "auto_update", "앱 시작 시와 4시간마다 자동으로 확인하고 설치"
        )
        self.rolled_back = os.environ.get("DOORWATCH_ROLLED_BACK") == "1"
        self.update_status = self.line(
            page, "업데이트 중에는 방문 경보가 잠시 중단될 수 있습니다.", margin=18
        )
        if self.rolled_back:
            self.update_status.config(
                text="이전 버전으로 복구했습니다. 이번 실행에서는 자동 업데이트를 건너뜁니다.",
                fg=GOLD,
            )
            self.link.config(text="이전 버전으로 복구됨", fg=GOLD)
        self.line(page, "비공개 저장소 인증", TEXT, 11, True)
        self.line(
            page,
            "GitHub CLI에 로그인하거나 DoorWatch 저장소의 콘텐츠 읽기 전용 토큰을 저장하세요.",
        )
        row = self.row(page)
        self.token = tk.StringVar(self.root)
        ttk.Entry(row, textvariable=self.token, show="●", width=26).pack(
            side="left", fill="x", expand=True, padx=(0, 8)
        )
        self.store_token = self.button(row, "토큰 저장", self.save_token)
        self.clear_token = self.button(
            row, "삭제", lambda: self.save_token(remove=True)
        )
        self.auth = self.line(page, "")
        self.tabs.bind("<<NotebookTabChanged>>", self.inspect_auth)

    def inspect_auth(self, event=None):
        if self.tabs.select() == str(self.update):
            self.jobs.submit(
                asyncio.to_thread(self.updates.has_token),
                lambda ok: self.auth.config(
                    text="인증 정보 사용 가능" if ok else "인증 정보를 확인하세요.",
                    fg=MUTED,
                ),
                lambda error: self.auth.config(text=error, fg=GOLD),
            )

    def save_token(self, remove=False):
        token = "" if remove else self.token.get().strip()
        self.token.set("")
        if not token and not remove:
            self.auth.config(text="저장할 GitHub 토큰을 입력하세요.", fg=GOLD)
            return
        for button in (self.store_token, self.clear_token):
            button.configure(state="disabled")

        def finish(error=None):
            for button in (self.store_token, self.clear_token):
                button.configure(state="normal")
            text = (
                "앱에 저장한 토큰을 삭제했습니다." if remove else "토큰을 저장했습니다."
            )
            self.auth.config(text=error or text, fg=ALERT if error else MINT)

        self.jobs.submit(
            asyncio.to_thread(self.updates.save_token, token),
            lambda _: finish(),
            finish,
        )

    def auto_update(self):
        if self.prefs["auto_update"].get() and not self.rolled_back:
            self.check(automatic=True)
        self.root.after(CHECK_INTERVAL, self.auto_update)

    def update_message(self, message, color=MUTED, busy=False):
        self.update_busy = busy
        self.check_button.configure(state="disabled" if busy else "normal")
        self.install_button.configure(
            state="disabled" if busy or not self.release else "normal"
        )
        self.update_status.config(text=message, fg=color)

    def check(self, automatic=False):
        if self.update_busy or self.closing or (automatic and self.rolled_back):
            return
        self.release = None
        self.update_message("새 버전 확인 중…", busy=True)

        def found(release):
            self.release = release
            if not release:
                self.update_message("최신 버전을 사용 중입니다.", MINT)
                return
            self.update_message(
                f"새 버전 {release.version}을 설치할 수 있습니다.", MINT
            )
            if automatic and self.prefs["auto_update"].get() and not self.closing:
                self.install()

        self.jobs.submit(
            asyncio.to_thread(self.updates.check_update),
            found,
            lambda error: self.update_message(error, ALERT),
        )

    def install(self):
        if self.closing or not self.release or self.update_busy:
            return
        self.installing = True
        self.update_message(
            f"{self.release.version} 다운로드 및 검증 중… 완료되면 다시 시작합니다.",
            MINT,
            True,
        )

        def failed(error):
            self.installing = False
            self.update_message(error, ALERT)

        self.jobs.submit(
            asyncio.to_thread(self.updates.install_update, self.release),
            lambda _: self.close(updated=True),
            failed,
        )

    def close(self, updated=False):
        if self.closing:
            return
        if not updated and self.installing:
            self.tabs.select(self.update)
            return
        if self.server_busy:
            self.root.after(200, lambda: self.close(updated))
            return
        self.closing = True
        if self.receiver:
            self.receiver.cancel()
        if updated and self.server.running:
            try:
                write_private(self.restart_flag, "1")
            except OSError:
                pass
        self.root.withdraw()

        def exit_app(_):
            self.jobs.close()
            self.destroyed = True
            self.root.destroy()

        self.jobs.submit(asyncio.to_thread(self.server.stop), exit_app, exit_app)


def main():
    from . import updates
    from .localserver import LocalServer
    from .paths import data_dir
    from .version import VERSION

    root = tk.Tk()
    App(root, data_dir(), VERSION, LocalServer(), updates)
    root.mainloop()
