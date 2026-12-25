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

from . import desktop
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
VISITS = {"door": "문 움직임", "gap": "문틈 변화", "person": "사람 감지"}
EVENTS = {**VISITS, "mode": "자동 경계 전환", "offline": "연결 끊김"}
SCREENS = {
    "none": "화면 유지",
    "switch": "데스크탑 이동" if sys.platform == "darwin" else "모든 창 최소화",
    "focus": "지정 앱 앞으로",
}


@dataclass(frozen=True)
class Actions:
    """One per-PC snapshot. The receiver never reads Tk variables."""

    enabled: bool = False
    door: str = "switch"
    gap: str = "switch"
    person: str = "switch"
    notify: frozenset[str] = frozenset(EVENTS)
    space: int | None = None
    app_id: str = ""
    app_name: str = ""
    fallback: bool = True

    def __post_init__(self):
        if type(self.enabled) is not bool or type(self.fallback) is not bool:
            raise ValueError("동작 설정을 확인하세요.")
        if self.space is not None and (
            type(self.space) is not int or not 1 <= self.space <= 9
        ):
            raise ValueError("데스크탑은 1~9 중에서 선택하세요.")
        for value in (self.app_id, self.app_name):
            if not isinstance(value, str) or (value and not value.isprintable()):
                raise ValueError("앱을 다시 선택하세요.")
        if self.notify.difference(EVENTS):
            raise ValueError("알림 설정을 확인하세요.")
        for event in VISITS:
            action = self.screen(event)
            if action not in SCREENS:
                raise ValueError("화면 동작을 확인하세요.")
            if action == "focus" and not (
                self.app_id.strip() and self.app_name.strip()
            ):
                raise ValueError("목록을 새로고침한 뒤 앞으로 가져올 앱을 선택하세요.")

    def as_dict(self):
        return {
            **{key: self.screen(key) for key in VISITS},
            "notify": sorted(self.notify),
            "app_id": self.app_id,
            "app_name": self.app_name,
            "fallback": self.fallback,
            "space": self.space,
        }

    def screen(self, event):
        return getattr(self, event) if event in VISITS else "none"

    def notifies(self, event):
        return ("mode" if event in ("armed", "disarmed") else event) in self.notify

    async def run(self, event, default_space, owner_name=None, *, test=False):
        screen, notify = self.screen(event), self.notifies(event)
        if not (self.enabled or test) or (screen == "none" and not notify):
            return ()
        return await asyncio.to_thread(
            desktop.react,
            event,
            self.space or default_space,
            screen=screen,
            app_id=self.app_id,
            fallback=self.fallback,
            notify=notify,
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
        return Actions(enabled), auto  # Legacy opt-in, with agent.toml's space.
    try:
        if not isinstance(data["actions"], dict):
            raise TypeError
        settings = data["actions"].copy()
        if not isinstance(settings["notify"], list) or not all(
            k in settings for k in VISITS
        ):
            raise TypeError
        settings["notify"] = frozenset(settings["notify"])
        return Actions(enabled=enabled, **settings), auto
    except (KeyError, TypeError, ValueError):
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
            ("경계 제어", "감지 시 동작", "PC 연결", "업데이트"),
            strict=True,
        ):
            self.tabs.add(page, text=name)
        root.minsize(580, 445)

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
        self.line(page, "이 PC의 감지 동작", TEXT, 11, True)
        self.action_summary = self.line(page, "", margin=10)
        self.button(
            self.row(page, 0),
            "감지 시 동작 설정",
            lambda: self.tabs.select(self.behavior),
        )
        self.summarize()
        self.render(None)

    def summarize(self):
        if not self.actions.enabled:
            self.action_summary.config(text="꺼짐  ·  상태만 표시합니다.", fg=GOLD)
            return

        def label(event):
            kind = self.actions.screen(event)
            value = self.actions.app_name if kind == "focus" else SCREENS[kind]
            if kind == "none":
                value = "알림만" if self.actions.notifies(event) else "동작 없음"
            return f"{VISITS[event]} → {value}"

        self.action_summary.config(text="    ".join(map(label, VISITS)), fg=MINT)

    def actions_page(self):
        page = self.behavior
        self.dirty = False
        self.apps_loaded = False
        self.testing = False
        self.line(page, "감지 시 동작", TEXT, 15, True)
        ttk.Checkbutton(
            page,
            text="이 PC에서 아래 동작 사용",
            variable=self.prefs["apply"],
            command=self.edited,
        ).pack(anchor="w", pady=(0, 12))
        table = self.row(page, 14)
        table.columnconfigure(1, weight=1)
        for col, label in enumerate(("감지 유형", "화면 동작", "알림", "동작 테스트")):
            self.label(table, label).grid(
                row=0,
                column=col,
                sticky="w" if col < 2 else "",
                padx=(0, 12 if col < 3 else 0),
                pady=(0, 3),
            )
        self.screens, self.notifications, self.test_buttons = {}, {}, []
        for i, (event, label) in enumerate(VISITS.items(), 1):
            self.label(table, label, TEXT, 10, True).grid(
                row=i, column=0, sticky="w", padx=(0, 18)
            )
            combo = ttk.Combobox(
                table, state="readonly", width=16, values=list(SCREENS.values())
            )
            combo.current(list(SCREENS).index(self.actions.screen(event)))
            combo.grid(row=i, column=1, sticky="ew", padx=(0, 16), pady=3)
            combo.bind("<<ComboboxSelected>>", self.edited)
            self.screens[event] = combo
            variable = tk.BooleanVar(self.root, value=self.actions.notifies(event))
            self.notifications[event] = variable
            ttk.Checkbutton(table, variable=variable, command=self.edited).grid(
                row=i, column=2, padx=(8, 19)
            )
            button = ttk.Button(
                table, text="테스트", width=7, command=lambda e=event: self.test(e)
            )
            button.grid(row=i, column=3, sticky="ew", pady=3)
            self.test_buttons.append(button)
        self.line(page, "앞으로 가져올 앱", TEXT, 11, True)
        row = self.row(page, 7)
        self.target = ttk.Combobox(row, width=26, state="readonly")
        self.target.pack(side="left", fill="x", expand=True, padx=(0, 8))
        self.target.bind("<<ComboboxSelected>>", self.edited)
        self.refresh = self.button(row, "목록 새로고침", self.refresh_apps)
        self.apps = []
        self.show_apps([], self.actions.app_name, self.actions.app_id)
        self.space = tk.StringVar(self.root, value=str(self.actions.space or 1))
        if sys.platform == "darwin":
            row = self.row(page, 7)
            self.label(row, "이동할 데스크탑", TEXT).pack(side="left")
            spaces = ttk.Combobox(
                row,
                width=3,
                state="readonly",
                textvariable=self.space,
                values=list(range(1, 10)),
            )
            spaces.pack(side="left", padx=10)
            spaces.bind("<<ComboboxSelected>>", self.edited)
            self.label(row, "Mission Control에서 Control + 번호를 켜세요.").pack(
                side="left"
            )
        self.fallback = tk.BooleanVar(self.root, value=self.actions.fallback)
        ttk.Checkbutton(
            page,
            text=f"지정 앱 전환에 실패하면 {SCREENS['switch']}",
            variable=self.fallback,
            command=self.edited,
        ).pack(anchor="w", pady=(0, 12))
        row = self.row(page, 15)
        for event in ("mode", "offline"):
            variable = tk.BooleanVar(self.root, value=self.actions.notifies(event))
            self.notifications[event] = variable
            ttk.Checkbutton(
                row,
                text=EVENTS[event] + " 알림",
                variable=variable,
                command=self.edited,
            ).pack(side="left", padx=(0, 20))
        row = self.row(page, 0)
        self.button(row, "설정 저장", self.save_actions, primary=True)
        self.action_note = self.label(
            row, "테스트는 저장 전에도 이 PC에서 실제로 실행됩니다."
        )
        self.action_note.config(wraplength=350)
        self.action_note.pack(side="left", padx=(6, 0), fill="x", expand=True)
        self.tabs.bind("<<NotebookTabChanged>>", self.open_actions, add="+")

    def edited(self, event=None):
        self.dirty = True
        self.action_note.config(text="저장하면 다음 감지부터 적용됩니다.", fg=GOLD)

    def open_actions(self, event=None):
        if self.tabs.select() == str(self.behavior) and not self.apps_loaded:
            self.refresh_apps()

    def selected_app(self):
        index = self.target.current()
        return self.apps[index] if 0 < index < len(self.apps) else ("", "")

    def show_apps(self, choices, name, app_id):
        # Keep a saved target even when its process has exited.
        self.apps = [("", ""), *choices]
        labels = ["실행 중인 앱 선택"]
        selected = 0
        for index, (title, identifier) in enumerate(choices, 1):
            if identifier == app_id:
                selected = index
            if sum(other == title for other, _ in choices) > 1:
                title = f"{title}  ({identifier})"
            labels.append(title)
        if app_id and not selected:
            selected = len(self.apps)
            self.apps.append((name, app_id))
            labels.append(name + ("  ·  미실행" if self.apps_loaded else ""))
        self.target.configure(values=labels)
        self.target.current(selected)

    def refresh_apps(self):
        if self.refresh.instate(["disabled"]):
            return
        self.refresh.configure(state="disabled")

        def done(choices):
            self.refresh.configure(state="normal")
            self.apps_loaded = True
            self.show_apps(choices, *self.selected_app())
            if not choices:
                self.action_note.config(
                    text="대상 앱을 열고 목록을 새로고침하세요.", fg=GOLD
                )

        def failed(error):
            self.refresh.configure(state="normal")
            self.action_note.config(text=error, fg=ALERT)

        self.jobs.submit(asyncio.to_thread(desktop.running_apps), done, failed)

    def draft(self):
        name, identifier = self.selected_app()
        return Actions(
            enabled=self.prefs["apply"].get(),
            **{k: list(SCREENS)[v.current()] for k, v in self.screens.items()},
            notify=frozenset(k for k, v in self.notifications.items() if v.get()),
            space=int(self.space.get()) if sys.platform == "darwin" else None,
            app_name=name,
            app_id=identifier,
            fallback=self.fallback.get(),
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
            text="저장됨  ·  "
            + (
                "다음 감지부터 적용됩니다."
                if draft.enabled
                else "동작 사용이 꺼져 있습니다."
            ),
            fg=MINT if draft.enabled else GOLD,
        )

    def test(self, event):
        if self.testing:
            return
        try:
            draft = self.draft()
        except ValueError as exc:
            self.action_note.config(text=str(exc), fg=ALERT)
            return
        kind = draft.screen(event)
        steps = []
        if kind == "focus":
            steps.append(f"{draft.app_name} 앞으로 가져오기")
            if draft.fallback:
                steps[-1] += f" (실패 시 {SCREENS['switch']})"
        elif kind == "switch":
            steps.append(
                SCREENS[kind] if draft.space is None else f"데스크탑 {draft.space} 이동"
            )
        if draft.notifies(event):
            steps.append("시스템 알림")
        if not steps:
            self.action_note.config(
                text="화면 유지와 알림 끄기가 선택돼 실행할 동작이 없습니다.", fg=MUTED
            )
            return
        if not messagebox.askokcancel(
            f"{VISITS[event]} 테스트",
            f"이 PC에서 지금 실행할까요?\n\n{' · '.join(steps)}\n\n다른 기기와 경계 모드에는 영향이 없습니다.",
            parent=self.root,
        ):
            return
        self.testing = True
        for button in self.test_buttons:
            button.configure(state="disabled")
        self.action_note.config(text="테스트 실행 중…", fg=MUTED)

        def finish(issues):
            self.testing = False
            for button in self.test_buttons:
                button.configure(state="normal")
            self.action_note.config(
                text=" · ".join(issues)
                if issues
                else "테스트 요청 완료  ·  실제 동작을 확인하세요.",
                fg=GOLD if issues else MINT,
            )

        self.jobs.submit(
            draft.run(event, 1, test=True), finish, lambda msg: finish([msg])
        )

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
        self.line(page, "DoorWatch 서버 연결", TEXT, 15, True)
        self.line(
            page,
            "서버에서 발급한 agent.toml을 불러오거나 연결 정보를 입력하세요.",
            margin=15,
        )
        self.fields = {}
        for key, name, value in (
            ("url", "서버 주소", ""),
            ("token", "연결 코드", ""),
            ("space", "데스크탑 (1~9)", "1"),
            ("ca_file", "CA 파일 (선택)", ""),
        ):
            self.fields[key] = var = tk.StringVar(self.root, value=value)
            if key == "space":
                continue
            row = self.row(page, 8)
            label = self.label(row, name, TEXT)
            label.configure(width=14)
            label.pack(side="left")
            ttk.Entry(
                row, textvariable=var, show="●" if key == "token" else "", width=29
            ).pack(side="left", fill="x", expand=True)
            if key == "ca_file":
                self.button(row, "찾기", self.choose_ca)
        self.line(
            page,
            "주소는 wss://서버주소:8765/ws 형식으로 입력하세요. 내부망의 ws:// 주소도 지원합니다.",
            margin=13,
        )
        row = self.row(page)
        self.button(row, "저장하고 연결", self.save_connection, primary=True)
        self.button(row, "agent.toml 불러오기", self.choose)
        self.saved = self.line(page, "")

    def choose_ca(self):
        path = filedialog.askopenfilename(parent=self.root, title="CA 인증서 파일 선택")
        if path:
            self.fields["ca_file"].set(path)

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
            if self.actions.space is None and not self.dirty:
                self.space.set(fields["space"])
            self.summarize()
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
        self.tabs.bind("<<NotebookTabChanged>>", self.inspect_auth, add="+")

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
