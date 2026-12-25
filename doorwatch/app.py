"""DoorWatch desktop agent. Tk owns all widgets; one asyncio loop owns the receiver."""

import asyncio
import json
import os
import queue
import sys
import tempfile
import threading
import tkinter as tk
from dataclasses import dataclass
from pathlib import Path
from tkinter import filedialog, messagebox, ttk

from . import desktop, login
from .agent import MODES, request_mode, run_agent
from .agent_config import AgentConfig

BACKGROUND = "#0e1722"
PANEL = "#172635"
BUTTON = "#263b4f"
TEXT = "#f3f7fc"
MUTED = "#b7c8da"
MINT = "#62edc8"
GOLD = "#ffd378"
ALERT = "#ff9191"
FONT = "Apple SD Gothic Neo" if sys.platform == "darwin" else "맑은 고딕"
CHECK_INTERVAL = 4 * 60 * 60 * 1000
SCREENS = {
    "none": "화면 유지",
    "switch": "데스크탑 이동" if sys.platform == "darwin" else "모든 창 최소화",
    "windows": "모니터별 창 배치",
}
COLORS = {
    "green": "#27D393",
    "yellow": "#FFCF43",
    "red": "#E33E52",
    "black": "#090C12",
    "idle": BUTTON,
}


@dataclass(frozen=True)
class Actions:
    """Only an armed Code Red can run the saved screen protocol."""

    enabled: bool = False
    screen: str = "switch"
    notify: bool = True
    space: int | None = None
    targets: tuple[tuple[str, str, bool], ...] = ()
    fallback: bool = True
    lock_if_blocked: bool = False

    def __post_init__(self):
        if any(
            type(flag) is not bool
            for flag in (self.enabled, self.notify, self.fallback, self.lock_if_blocked)
        ):
            raise ValueError("프로토콜 설정을 확인하세요.")
        if self.space is not None and (
            type(self.space) is not int or not 1 <= self.space <= 9
        ):
            raise ValueError("데스크탑은 1~9 중에서 선택하세요.")
        if self.screen not in SCREENS or len(self.targets) > 3:
            raise ValueError("화면 동작과 모니터 수를 확인하세요.")
        if self.screen == "windows" and not self.targets:
            raise ValueError("모니터에 표시할 창을 선택하세요.")
        screens, windows = set(), set()
        for display, window, full in self.targets:
            if (
                not all(
                    isinstance(k, str) and k.strip() and k.isprintable()
                    for k in (display, window)
                )
                or type(full) is not bool
            ):
                raise ValueError("모니터와 창을 다시 선택하세요.")
            if display in screens or window in windows:
                raise ValueError("각 모니터에 서로 다른 창을 선택하세요.")
            screens.add(display)
            windows.add(window)

    def as_dict(self):
        return {
            "screen": self.screen,
            "notify": self.notify,
            "space": self.space,
            "targets": self.targets,
            "fallback": self.fallback,
            "lock_if_blocked": self.lock_if_blocked,
        }

    async def run(self, event, default_space, owner_name=None, *, test=False):
        if not (self.enabled or test) or event not in (
            "gap",
            "person",
            "armed",
            "disarmed",
            "offline",
        ):
            return ()
        screen = self.screen if event in ("person", "gap") else "none"
        if screen == "none" and not self.notify:
            return ()
        return await asyncio.to_thread(
            desktop.react,
            event,
            self.space or default_space,
            screen=screen,
            targets=self.targets,
            fallback=self.fallback,
            lock_if_blocked=(
                sys.platform == "win32" and screen != "none" and self.lock_if_blocked
            ),
            notify=self.notify,
            owner_name=owner_name,
            test=test,
        )


def preferences(path: Path):
    try:
        data = json.loads(path.read_text("utf-8"))
    except (OSError, ValueError):
        data = {}
    if not isinstance(data, dict):
        data = {}
    auto = data.get("auto_update") is True
    enabled = data.get("apply") is True
    if "actions" not in data:
        return Actions(enabled), auto
    try:
        settings = data["actions"].copy()
        if "screen" in settings:
            if not isinstance(settings["targets"], list):
                raise TypeError
            settings["targets"] = tuple(tuple(t) for t in settings["targets"])
            return Actions(enabled=enabled, **settings), auto
        # v0.3 had one setting per signal. Never guess a particular window
        # from a previously saved application path.
        old = [settings[k] for k in ("gap", "person", "door")]
        alerts = settings["notify"]
        if (
            not all(kind in ("focus", "switch", "none") for kind in old)
            or not isinstance(alerts, list)
            or any(
                n not in ("gap", "person", "door", "mode", "offline") for n in alerts
            )
        ):
            raise ValueError
        fallback = settings["fallback"]
        switch = "switch" in old[:2] or (fallback and "focus" in old[:2])
        return Actions(
            enabled,
            "switch" if switch else "none",
            bool(alerts),
            settings["space"],
            (),
            fallback,
        ), auto
    except (AttributeError, KeyError, TypeError, ValueError):
        return Actions(), auto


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


def code_of(state):
    if not state or state["status"] in ("starting", "offline"):
        return "black"
    if not state.get("armed", True):
        return "idle"
    if state.get("reason") == "door":
        return "yellow"
    if state.get("code") in COLORS:
        return state["code"]
    return "red" if state["status"] == "person" else "green"


def describe(state):
    if state is None:
        return (
            "Code Black  ·  연결 대기",
            TEXT,
            "방문 카메라 확인 대기",
            "토스 프론트 확인 대기",
        )
    code = code_of(state)
    camera = {"offline": "연결 끊김", "starting": "준비 중"}.get(
        state["status"], "정상"
    )
    title = {
        "black": "Code Black  ·  카메라 " + camera,
        "red": "Code Red  ·  "
        + ("문틈 변화" if state.get("reason") == "gap" else "사람 감지"),
        "yellow": "Code Yellow  ·  문 움직임",
        "green": "Code Green  ·  정상",
        "idle": "경계 해제",
    }[code]
    color = BACKGROUND if code in ("green", "yellow") else TEXT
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
        while not self.loop.is_closed() and not self.events.empty():
            callback, result = self.events.get_nowait()
            callback(result)


class App:
    def __init__(self, root, folder, version, updates):
        self.root = root
        self.agent_path = folder / "agent.toml"
        self.pref_path = folder / "desktop.json"
        self.updates = updates
        self.jobs = Jobs()
        self.config = self.receiver = self.state = self.release = None
        self.receiver_id = 0
        self.mode_busy = self.update_busy = False
        self.installing = self.closing = self.destroyed = False
        self.actions, auto = preferences(self.pref_path)
        self.prefs = {
            "apply": tk.BooleanVar(root, value=self.actions.enabled),
            "auto_update": tk.BooleanVar(root, value=auto),
        }
        self.window(version)
        self.control_page()
        self.actions_page()
        self.settings_page()
        self.update_page(version)
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.poll()
        if self.agent_path.is_file():
            self.load_connection()
        else:
            self.tabs.select(self.settings)
        if self.rolled_back:
            self.tabs.select(self.update)
        self.auto_timer = root.after(1500, self.auto_update)

    def window(self, version):
        root = self.root
        root.title("DoorWatch Agent")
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
        style.configure(
            "TNotebook",
            background=BACKGROUND,
            borderwidth=0,
            tabmargins=0,
            bordercolor=PANEL,
            lightcolor=PANEL,
            darkcolor=PANEL,
        )
        style.configure(
            "TNotebook.Tab",
            padding=(14, 10),
            borderwidth=0,
            bordercolor=BACKGROUND,
            lightcolor=BACKGROUND,
            darkcolor=BACKGROUND,
        )
        style.map(
            "TNotebook.Tab",
            padding=[("selected", (14, 10)), ("!selected", (14, 10))],
            bordercolor=[("selected", PANEL)],
            lightcolor=[("selected", PANEL)],
            darkcolor=[("selected", PANEL)],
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
        style.configure(
            "TCombobox",
            padding=5,
            arrowsize=14,
            arrowcolor=MINT,
            bordercolor=BUTTON,
            lightcolor=BUTTON,
            darkcolor=BUTTON,
        )
        style.map(
            "TCombobox",
            foreground=[("readonly", TEXT)],
            fieldbackground=[("readonly", BACKGROUND)],
            selectbackground=[("readonly", BACKGROUND)],
            selectforeground=[("readonly", TEXT)],
            background=[("readonly", BUTTON)],
        )
        root.option_add("*TCombobox*Listbox.font", (FONT, 10))
        root.option_add("*TCombobox*Listbox.foreground", TEXT)
        root.option_add("*TCombobox*Listbox.background", BACKGROUND)
        root.option_add("*TCombobox*Listbox.selectBackground", BUTTON)
        root.option_add("*TCombobox*Listbox.selectForeground", MINT)
        style.map(
            "TCheckbutton",
            background=[("active", PANEL)],
            indicatorbackground=[("selected", MINT), ("!selected", MUTED)],
        )
        top = tk.Frame(root, bg=BACKGROUND)
        top.pack(fill="x", padx=22, pady=(16, 13))
        self.label(top, "DoorWatch", TEXT, 18, True).pack(side="left")
        self.label(top, f"v{version}").pack(side="left", padx=10, pady=(5, 0))
        self.link = self.label(top, "연결 설정 필요", GOLD)
        self.link.pack(side="right")
        self.tabs = ttk.Notebook(root)
        self.tabs.pack(fill="both", expand=True, padx=20, pady=(0, 18))
        self.control, self.behavior, self.settings, self.update = [
            tk.Frame(self.tabs, bg=PANEL, padx=22, pady=19) for _ in range(4)
        ]
        for page, name in zip(
            (self.control, self.behavior, self.settings, self.update),
            ("경계 제어", "프로토콜", "PC 연결", "업데이트"),
            strict=True,
        ):
            self.tabs.add(page, text=name)
        root.minsize(680, 505)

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
                self.poll_timer = self.root.after(90, self.poll)

    def persist(self, actions):
        data = {
            "apply": actions.enabled,
            "actions": actions.as_dict(),
            "auto_update": self.prefs["auto_update"].get(),
        }
        write_private(self.pref_path, json.dumps(data, ensure_ascii=False))

    def save_pref(self, key):
        try:
            self.persist(self.actions)
        except OSError:
            value = self.prefs[key]
            value.set(not value.get())
            messagebox.showerror(
                "저장 실패", "설정 폴더의 쓰기 권한을 확인하세요.", parent=self.root
            )
            return
        if key == "auto_update" and self.prefs[key].get():
            self.check(automatic=True)

    def control_page(self):
        page = self.control
        self.headline = self.line(page, "연결 대기", MUTED, 19, True, margin=14)
        self.headline.config(
            padx=14, pady=14, highlightthickness=1, highlightbackground=MUTED
        )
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
            page, "PC 연결 탭에서 서버 주소와 공통 비밀번호로 로그인하세요.", margin=22
        )
        self.line(page, "이 PC의 프로토콜", TEXT, 11, True)
        self.action_summary = self.line(page, "", margin=10)
        self.button(
            self.row(page, 0),
            "프로토콜 설정",
            lambda: self.tabs.select(self.behavior),
        )
        self.summarize()
        self.render(None)

    def summarize(self):
        plan = self.actions
        if not plan.enabled:
            self.action_summary.config(
                text="꺼짐  ·  이 PC에서는 상태만 표시합니다.", fg=GOLD
            )
            return
        label = SCREENS[plan.screen]
        if plan.screen == "windows":
            label += f"  {len(plan.targets)}개"
        if sys.platform == "win32" and plan.screen != "none" and plan.lock_if_blocked:
            label += "  ·  전체화면이 남으면 잠금"
        notify = "알림 켜짐" if plan.notify else "알림 꺼짐"
        self.action_summary.config(
            text=f"Code Red  →  {label}    ·    {notify}", fg=MINT
        )

    def actions_page(self):
        page = self.behavior
        self.dirty = self.testing = self.apps_loaded = False
        self.test_timer = None
        self.line(page, "Code Red 프로토콜", TEXT, 15, True)
        self.line(
            page,
            "문틈 변화 또는 사람이 감지되면 한 번 실행합니다. 문 흔들림은 Yellow로만 표시합니다.",
            margin=12,
        )
        row = self.row(page, 10)
        for flag, text, value in (
            ("apply", "이 PC에서 프로토콜 사용", self.actions.enabled),
            ("notify", "시스템 알림", self.actions.notify),
        ):
            self.prefs[flag] = tk.BooleanVar(self.root, value=value)
            ttk.Checkbutton(
                row, text=text, variable=self.prefs[flag], command=self.edited
            ).pack(side="left", padx=(0, 20))
        row = self.row(page, 14)
        self.label(row, "화면 동작", TEXT, 10, True).pack(side="left", padx=(0, 14))
        self.screen = ttk.Combobox(
            row, state="readonly", width=18, values=list(SCREENS.values())
        )
        self.screen.current(list(SCREENS).index(self.actions.screen))
        self.screen.pack(side="left", fill="x", expand=True, padx=(0, 8))
        self.screen.bind("<<ComboboxSelected>>", self.edited)
        self.refresh = self.button(row, "창 새로고침", self.refresh_windows)
        grid = self.row(page, 4)
        grid.columnconfigure(1, weight=1)
        for i, title in enumerate(("모니터", "열려 있는 창  ·  최대 3개", "전체화면")):
            self.label(grid, title).grid(row=0, column=i, sticky="w", pady=(0, 4))
        self.rows = []
        for i in range(3):
            monitor = ttk.Combobox(grid, state="readonly", width=15)
            window = ttk.Combobox(grid, state="readonly", width=29)
            full = tk.BooleanVar(self.root, value=True)
            check = ttk.Checkbutton(grid, variable=full, command=self.edited)
            for j, widget in enumerate((monitor, window, check)):
                widget.grid(
                    row=i + 1,
                    column=j,
                    sticky="ew" if j < 2 else "",
                    padx=(0, 8),
                    pady=4,
                )
                if j < 2:
                    widget.bind("<<ComboboxSelected>>", self.edited)
            self.rows.append((monitor, window, full, check))
        self.monitor_list, self.window_list = [], []
        self.show_catalog([], [], self.actions.targets)
        self.detail = self.line(
            page, "창을 닫거나 앱을 다시 실행하면 창을 다시 선택하세요.", margin=9
        )
        self.space = tk.StringVar(self.root, value=str(self.actions.space or 1))
        self.fallback = tk.BooleanVar(self.root, value=self.actions.fallback)
        row = self.row(page, 10)
        self.fallback_check = ttk.Checkbutton(
            row,
            text=f"창 배치 실패 시 {SCREENS['switch']}",
            variable=self.fallback,
            command=self.edited,
        )
        self.fallback_check.pack(side="left")
        if sys.platform == "win32":
            self.lock_if_blocked = tk.BooleanVar(
                self.root, value=self.actions.lock_if_blocked
            )
            self.lock_check = ttk.Checkbutton(
                self.row(page, 10),
                text="최소화 후에도 기존 전체화면이 남으면 PC 잠금 (끄면 경고만)",
                variable=self.lock_if_blocked,
                command=self.edited,
            )
            self.lock_check.pack(side="left")
        if sys.platform == "darwin":
            self.label(row, "데스크탑 번호").pack(side="left", padx=(15, 6))
            spaces = ttk.Combobox(
                row,
                width=3,
                state="readonly",
                textvariable=self.space,
                values=list(range(1, 10)),
            )
            spaces.pack(side="left")
            spaces.bind("<<ComboboxSelected>>", self.edited)
        row = self.row(page, 8)
        self.button(row, "설정 저장", self.save_actions, primary=True)
        self.test_button = self.button(row, "테스트", self.test)
        self.test_buttons = [self.test_button]
        if sys.platform == "win32":
            self.test_buttons.append(
                self.button(row, "5초 후 테스트", lambda: self.test(delay=5))
            )
        self.action_note = self.label(row, "저장 후 다음 경보부터 적용됩니다.")
        self.action_note.config(wraplength=216 if sys.platform == "win32" else 320)
        self.action_note.pack(side="left", padx=(4, 0), fill="x", expand=True)
        self.configure_rows()
        self.tabs.bind("<<NotebookTabChanged>>", self.open_actions, add="+")

    def selected_screen(self):
        return list(SCREENS)[self.screen.current()]

    def configure_rows(self):
        active = self.selected_screen() == "windows"
        for monitor, window, _, check in self.rows:
            monitor.configure(state="readonly" if active else "disabled")
            window.configure(state="readonly" if active else "disabled")
            check.configure(state="normal" if active else "disabled")
        self.fallback_check.configure(state="normal" if active else "disabled")
        if sys.platform == "win32":
            self.lock_check.configure(
                state="disabled" if self.selected_screen() == "none" else "normal"
            )
        if active:
            self.open_actions()

    def edited(self, event=None):
        self.dirty = True
        self.configure_rows()
        for monitor, window, _, _ in self.rows:
            if event and event.widget is window:
                self.detail.config(
                    text=window.get() if window.current() > 0 else "창을 선택하세요.",
                    fg=MUTED,
                )
        self.action_note.config(text="변경한 설정을 저장하세요.", fg=GOLD)

    def open_actions(self, event=None):
        if (
            self.tabs.select() == str(self.behavior)
            and self.selected_screen() == "windows"
            and not self.apps_loaded
        ):
            self.refresh_windows()

    def selections(self):
        return [
            (
                self.monitor_list[m.current()][0],
                self.window_list[w.current()][0],
                full.get(),
            )
            for m, w, full, _ in self.rows
        ]

    def show_catalog(self, monitors, windows, selected):
        self.current_monitors = {key for key, _ in monitors}
        self.current_windows = {key for key, _ in windows}
        self.monitor_list = [("", "선택 안 함"), *monitors]
        self.window_list = [("", "창 선택"), *windows]
        for i, (monitor, window, _) in enumerate(selected, 1):
            if monitor and monitor not in dict(self.monitor_list):
                self.monitor_list.append((monitor, f"이전 화면 {i} · 끊김"))
            if window and window not in dict(self.window_list):
                self.window_list.append((window, f"이전 창 {i} · 다시 선택"))
        for i, (m, w, full, _) in enumerate(self.rows):
            a, b, c = selected[i] if i < len(selected) else ("", "", True)
            for box, items, value in (
                (m, self.monitor_list, a),
                (w, self.window_list, b),
            ):
                box.configure(values=[v for _, v in items])
                box.current([k for k, _ in items].index(value))
            if not a and not b and i < len(monitors):
                m.current(i + 1)
            full.set(c)

    def refresh_windows(self):
        if self.refresh.instate(["disabled"]):
            return
        self.refresh.configure(state="disabled")
        self.detail.config(text="모니터와 창을 확인하는 중…", fg=MUTED)

        def done(catalog):
            self.refresh.configure(state="normal")
            self.apps_loaded = True
            monitors, windows = catalog
            old = self.selections()
            self.show_catalog(monitors, windows, old)
            missing = any(
                w and (m not in self.current_monitors or w not in self.current_windows)
                for m, w, _ in old
            )
            self.detail.config(
                text="연결이 끊긴 화면이나 닫힌 창을 다시 선택하세요."
                if missing
                else f"모니터 {len(monitors)}대  ·  창 {len(windows)}개  ·  창을 다시 열면 재선택이 필요합니다.",
                fg=GOLD if missing else MUTED,
            )

        def failed(error):
            self.refresh.configure(state="normal")
            self.detail.config(text=error, fg=ALERT)

        self.jobs.submit(asyncio.to_thread(desktop.window_catalog), done, failed)

    def draft(self):
        targets = ()
        screen = self.selected_screen()
        if screen == "windows":
            if not self.apps_loaded:
                raise ValueError("창 새로고침 후 모니터와 창을 지정하세요.")
            targets = tuple(t for t in self.selections() if t[1])
            if any(
                m not in self.current_monitors or w not in self.current_windows
                for m, w, _ in targets
            ):
                raise ValueError("연결이 끊긴 화면이나 닫힌 창을 다시 선택하세요.")
        return Actions(
            self.prefs["apply"].get(),
            screen,
            self.prefs["notify"].get(),
            int(self.space.get()) if sys.platform == "darwin" else None,
            targets,
            self.fallback.get(),
            lock_if_blocked=sys.platform == "win32" and self.lock_if_blocked.get(),
        )

    def save_actions(self):
        try:
            draft = self.draft()
            self.persist(draft)
        except ValueError as exc:
            self.action_note.config(text=str(exc), fg=ALERT)
            return
        except OSError:
            self.action_note.config(
                text="설정 폴더의 쓰기 권한을 확인하세요.", fg=ALERT
            )
            return
        self.dirty = False
        self.actions = draft
        self.summarize()
        self.action_note.config(
            text="저장됨  ·  다음 Code Red부터 적용됩니다."
            if draft.enabled
            else "저장됨  ·  프로토콜 사용이 꺼져 있습니다.",
            fg=MINT if draft.enabled else GOLD,
        )

    def test(self, delay=0):
        if self.testing or self.closing:
            return
        try:
            draft = self.draft()
        except ValueError as exc:
            self.action_note.config(text=str(exc), fg=ALERT)
            return
        if draft.screen == "none" and not draft.notify:
            self.action_note.config(text="실행할 동작이 없습니다.", fg=MUTED)
            return
        steps = [SCREENS[draft.screen]]
        if draft.screen == "windows":
            steps[0] += f" ({len(draft.targets)}개)"
            if draft.fallback:
                steps.append("실패 시 " + SCREENS["switch"])
        if draft.notify:
            steps.append("시스템 알림")
        prompt = (
            f"{delay}초 후에 실행할까요?\n확인을 누른 뒤 게임을 맨 앞으로 가져오세요."
            if delay
            else "이 PC에서 지금 실행할까요?"
        )
        if sys.platform == "win32":
            steps.append("테스트에서는 PC 잠금 안 함")
        if not messagebox.askokcancel(
            "Code Red 테스트",
            f"{prompt}\n\n{' · '.join(steps)}\n\n다른 기기와 경계 모드에는 영향이 없습니다.",
            parent=self.root,
        ):
            return
        self.testing = True
        for button in self.test_buttons:
            button.configure(state="disabled")

        def finish(issues):
            self.testing = False
            for button in self.test_buttons:
                button.configure(state="normal")
            self.action_note.config(
                text=" · ".join(issues)
                if issues
                else "테스트 완료  ·  실제 화면을 확인하세요.",
                fg=GOLD if issues else MINT,
            )

        def countdown(remaining):
            if self.closing:
                return
            if remaining:
                self.action_note.config(
                    text=f"{remaining}초 후 테스트  ·  게임으로 전환하세요.", fg=GOLD
                )
                self.test_timer = self.root.after(1000, countdown, remaining - 1)
                return
            self.test_timer = None
            self.action_note.config(text="테스트 실행 중…", fg=MUTED)
            self.jobs.submit(
                draft.run("person", 1, test=True), finish, lambda msg: finish([msg])
            )

        countdown(delay)

    def render(self, state):
        self.state = state
        text, color, camera, front = describe(state)
        if state is None and not self.config:
            text = "서버 연결 설정 필요"
        self.headline.config(
            text=text,
            fg=color,
            bg=COLORS[code_of(state)] if state or self.config else BUTTON,
        )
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

        config = self.config

        async def act(event, owner_name):
            if current != self.receiver_id or self.closing:
                return
            actions = self.actions
            issues = await actions.run(event, config.space, owner_name)
            if issues:

                def warn(message):
                    if current == self.receiver_id and actions is self.actions:
                        self.action_summary.config(text=message, fg=GOLD)
                        self.action_note.config(text=message, fg=GOLD)

                self.jobs.events.put((warn, " · ".join(issues)))

        stream = run_agent(config, on_state=report, on_action=act)
        self.receiver = self.jobs.submit(stream, show, failed)

    def settings_page(self):
        page = self.settings
        self.line(page, "DoorWatch 로그인", TEXT, 15, True)
        self.line(
            page,
            "브라우저와 토스 프론트에서 사용하는 공통 비밀번호로 연결합니다.",
            margin=16,
        )
        self.address = tk.StringVar(self.root)
        self.password = tk.StringVar(self.root)
        self.login_widgets = []
        for label, variable in (
            ("서버 IP", self.address),
            ("공통 비밀번호", self.password),
        ):
            row = self.row(page, 9)
            name = self.label(row, label, TEXT)
            name.configure(width=13)
            name.pack(side="left")
            entry = ttk.Entry(
                row,
                textvariable=variable,
                width=27,
                show="●" if variable is self.password else "",
            )
            entry.pack(side="left", fill="x", expand=True)
            entry.bind("<Return>", lambda _: self.sign_in())
            self.login_widgets.append(entry)
        self.line(
            page,
            "예시  192.168.0.20   ·   HTTPS 8767\n서버에서 표시한 인증서 지문을 확인한 뒤 비밀번호를 전송합니다.",
            margin=16,
        )
        row = self.row(page)
        self.login_widgets.extend(
            (
                self.button(row, "로그인", self.sign_in, primary=True),
                self.button(row, "agent.toml 불러오기", self.choose),
            )
        )
        self.saved = self.line(page, "기존 연결 파일도 사용할 수 있습니다.")

    def sign_in(self):
        if self.login_widgets[0].instate(["disabled"]):
            return
        try:
            ip = login.endpoint(self.address.get())
        except ValueError as exc:
            self.saved.config(text=str(exc), fg=ALERT)
            return
        password = self.password.get()
        if not password:
            self.saved.config(text="공통 비밀번호를 입력하세요.", fg=ALERT)
            return
        self.password.set("")
        self.saved.config(text="서버 인증서를 확인하고 있습니다…", fg=MUTED)
        for widget in self.login_widgets:
            widget.configure(state="disabled")

        def finish(message, color=ALERT):
            for widget in self.login_widgets:
                widget.configure(state="normal")
            self.saved.config(text=message, fg=color)

        def verify(pem):
            if self.closing:
                return
            digest = login.fingerprint(pem)
            if not messagebox.askokcancel(
                "서버 인증서 확인",
                f"https://{ip}:8767\n\nSHA-256\n{digest}\n\n"
                "서버에서 표시한 지문과 모두 일치할 때만 확인을 누르세요.",
                parent=self.root,
                default=messagebox.CANCEL,
            ):
                finish("로그인을 취소했습니다. 기존 연결은 유지됩니다.", MUTED)
                return
            self.saved.config(text="로그인 중…", fg=MUTED)

            def issued(token):
                if self.closing:
                    return
                # Persist the new public certificate first. A failed token save
                # must leave the old configuration and its trust anchor intact.
                cert = self.agent_path.with_name(f"server-{digest}.pem")
                try:
                    write_private(cert, pem)
                    save_agent(
                        self.agent_path,
                        {
                            "url": f"wss://{ip}:8767/ws",
                            "token": token,
                            "space": str(self.config.space if self.config else 1),
                            "ca_file": str(cert),
                        },
                    )
                except (ValueError, OSError):
                    finish("연결 정보를 저장할 수 없습니다. 설정 폴더를 확인하세요.")
                    return
                finish("로그인했습니다.", MINT)
                self.load_connection()
                self.tabs.select(self.control)

            self.jobs.submit(login.login(ip, pem, password), issued, finish)

        self.jobs.submit(asyncio.to_thread(login.inspect_server, ip), verify, finish)

    def choose(self):
        path = filedialog.askopenfilename(
            parent=self.root,
            title="PC 수신기 설정 불러오기",
            filetypes=[("agent.toml", "*.toml")],
        )
        if path:
            self.load_connection(Path(path))

    def load_connection(self, imported=None):
        try:
            fields = agent_settings(imported or self.agent_path)
            if imported:
                if not messagebox.askokcancel(
                    "기존 연결 가져오기",
                    f"{fields['url']}\n\n이 파일의 연결 정보를 저장하고 연결할까요?",
                    parent=self.root,
                ):
                    return
                save_agent(self.agent_path, fields)
        except (ValueError, OSError):
            self.tabs.select(self.settings)
            self.saved.config(
                text="agent.toml의 주소, 연결 코드, 인증서 경로와 폴더 권한을 확인하세요.",
                fg=ALERT,
            )
            return
        try:
            self.address.set(login.endpoint(fields["url"]))
        except ValueError:
            self.address.set("")
        self.password.set("")
        self.config = AgentConfig(
            fields["url"],
            fields["token"],
            int(fields["space"]),
            fields["ca_file"] or None,
        )
        if self.actions.space is None and not self.dirty:
            self.space.set(fields["space"])
        self.saved.config(text=f"저장된 서버  ·  {fields['url']}", fg=MINT)
        self.summarize()
        self.connect()
        if imported:
            self.tabs.select(self.control)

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
        self.line(page, "공개 릴리스에서 업데이트 서명과 파일 무결성을 검사합니다.")

    def auto_update(self):
        if self.prefs["auto_update"].get() and not self.rolled_back:
            self.check(automatic=True)
        self.auto_timer = self.root.after(CHECK_INTERVAL, self.auto_update)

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
        self.closing = True
        for timer in (
            getattr(self, "poll_timer", None),
            getattr(self, "auto_timer", None),
            getattr(self, "test_timer", None),
        ):
            if timer:
                self.root.after_cancel(timer)
        if self.receiver:
            self.receiver.cancel()
        self.jobs.close()
        self.destroyed = True
        self.root.destroy()


def main():
    from . import updates
    from .paths import data_dir
    from .version import VERSION

    root = tk.Tk()
    App(root, data_dir(), VERSION, updates)
    root.mainloop()
