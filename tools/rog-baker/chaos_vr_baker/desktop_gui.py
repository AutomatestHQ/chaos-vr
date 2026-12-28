# SPDX-License-Identifier: MIT
"""Native tkinter GUI for managing Chaos VR Companion movies, rides, and server status."""
from __future__ import annotations

import subprocess
import threading
import tkinter as tk
from pathlib import Path
from tkinter import filedialog, messagebox, ttk

from .companion_server import (
    DEFAULT_CERT_DIR,
    build_pairing_uri,
    detect_local_lan_ips,
    ensure_auth_token,
    ensure_pinned_tls_cert,
    read_tunnel_state,
)
from .library_manager import ChaosVrLibraryManager
from .version_resolver import resolve_baker_version

# Caliber v2.0 + Voxel Emerald palette (zero legacy sapphire hexes).
BG_DARK = "#0F172A"
CARD_BG = "#162033"
BORDER_SLATE = "#64748B"
EMERALD_BG = "#3C8527"
EMERALD_HI = "#4ADE32"
GARNET_DEL = "#C4162A"
TEXT_WHITE = "#FFFFFF"
TEXT_MUTED = "#CBD5E1"

SERVICE_NAME = "chaos-vr-companion.service"


def _fmt_size(num_bytes: int) -> str:
    mb = num_bytes / (1024 * 1024)
    if mb >= 1024:
        return f"{mb / 1024:.2f} GB"
    if mb >= 1:
        return f"{mb:.1f} MB"
    return f"{num_bytes / 1024:.0f} KB"


def _service_is_active() -> bool:
    try:
        proc = subprocess.run(
            ["systemctl", "--user", "is-active", SERVICE_NAME],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        return proc.stdout.strip() == "active"
    except (OSError, subprocess.TimeoutExpired):
        return False


class ChaosVrCompanionApp:
    def __init__(self, root: tk.Tk) -> None:
        self.root = root
        ver = resolve_baker_version(Path(__file__))["version"]
        self.root.title(f"Chaos VR Companion v{ver}")
        self.root.geometry("980x660")
        self.root.minsize(820, 540)
        self.root.configure(bg=BG_DARK)
        self.manager = ChaosVrLibraryManager()
        self._busy = False

        self.status_var = tk.StringVar(value="Ready.")
        self.srv_var = tk.StringVar(value="CHECKING...")
        self.url_var = tk.StringVar(value="")
        self.stereo_var = tk.StringVar(value="AUTO")
        self.title_var = tk.StringVar(value="")

        self._configure_styles()
        self._build_header()
        self._build_tabs()
        self._build_footer()
        self.refresh_all()

    def _configure_styles(self) -> None:
        style = ttk.Style(self.root)
        try:
            style.theme_use("clam")
        except tk.TclError:
            pass
        style.configure("TNotebook", background=BG_DARK, borderwidth=0)
        style.configure("TNotebook.Tab", background=CARD_BG, foreground=TEXT_WHITE, padding=(16, 8))
        style.map("TNotebook.Tab", background=[("selected", EMERALD_BG)])
        style.configure("Treeview", background=CARD_BG, foreground=TEXT_WHITE, fieldbackground=CARD_BG, rowheight=28)
        style.configure("Treeview.Heading", background=BG_DARK, foreground=EMERALD_HI, relief="flat")

    def _btn(
        self,
        parent: tk.Widget,
        text: str,
        cmd: object,
        bg: str = CARD_BG,
        fg: str = TEXT_WHITE,
        border: str = BORDER_SLATE,
    ) -> tk.Button:
        return tk.Button(
            parent,
            text=text,
            command=cmd,  # type: ignore[arg-type]
            bg=bg,
            fg=fg,
            activebackground=EMERALD_BG,
            activeforeground=TEXT_WHITE,
            relief="flat",
            highlightthickness=1,
            highlightbackground=border,
            padx=12,
            pady=6,
            cursor="hand2",
        )

    def _build_header(self) -> None:
        hdr = tk.Frame(self.root, bg=CARD_BG, highlightthickness=1, highlightbackground=BORDER_SLATE, padx=14, pady=10)
        hdr.pack(fill="x", padx=12, pady=(12, 6))

        left = tk.Frame(hdr, bg=CARD_BG)
        left.pack(side="left")
        tk.Label(left, text="Chaos VR Companion", bg=CARD_BG, fg=TEXT_WHITE, font=("Sans", 15, "bold")).pack(anchor="w")
        tk.Label(left, textvariable=self.srv_var, bg=CARD_BG, fg=EMERALD_HI, font=("Sans", 10, "bold")).pack(anchor="w")

        right = tk.Frame(hdr, bg=CARD_BG)
        right.pack(side="right")
        self._btn(right, "Start / Stop Server", self._toggle_server, bg=EMERALD_BG, border=EMERALD_HI).pack(side="left", padx=4)
        self._btn(right, "Copy Pairing URI (LAN + Internet)", self._copy_pairing_uri).pack(side="left", padx=4)
        self._btn(right, "Refresh", self.refresh_all).pack(side="left", padx=4)

    def _build_tabs(self) -> None:
        nb = ttk.Notebook(self.root)
        nb.pack(fill="both", expand=True, padx=12, pady=6)

        movies_tab = tk.Frame(nb, bg=BG_DARK)
        exp_tab = tk.Frame(nb, bg=BG_DARK)
        nb.add(movies_tab, text="Movies Library")
        nb.add(exp_tab, text="VR Experiences")

        # Movies Tree
        self.movies_tree = self._make_tree(movies_tab, ("filename", "stereo", "size", "status"))
        self.movies_tree.pack(fill="both", expand=True, padx=8, pady=8)

        m_btns = tk.Frame(movies_tab, bg=BG_DARK)
        m_btns.pack(fill="x", padx=8, pady=(0, 8))
        self._btn(m_btns, "Import Movie...", self._import_movie, bg=EMERALD_BG, border=EMERALD_HI).pack(side="left", padx=3)
        self._btn(m_btns, "Preprocess for Direct VR Stream (3D + 60fps)", self._preprocess_selected_movie, bg=EMERALD_BG, border=EMERALD_HI).pack(side="left", padx=3)
        self._btn(m_btns, "Push to Phone (ADB)", self._push_selected_movie).pack(side="left", padx=3)
        self._btn(m_btns, "Remove from Library", lambda: self._remove_selected("movies")).pack(side="right", padx=3)
        self._btn(m_btns, "Delete from Disk", lambda: self._delete_selected("movies"), bg=GARNET_DEL, fg=TEXT_WHITE, border=BORDER_SLATE).pack(side="right", padx=3)

        # Experiences URL import bar
        imp = tk.Frame(exp_tab, bg=CARD_BG, highlightthickness=1, highlightbackground=BORDER_SLATE, padx=10, pady=8)
        imp.pack(fill="x", padx=8, pady=(8, 4))
        tk.Label(imp, text="URL:", bg=CARD_BG, fg=TEXT_MUTED).pack(side="left")
        tk.Entry(imp, textvariable=self.url_var, bg=BG_DARK, fg=TEXT_WHITE, insertbackground=TEXT_WHITE, width=38).pack(side="left", padx=6)
        tk.Label(imp, text="Title:", bg=CARD_BG, fg=TEXT_MUTED).pack(side="left")
        tk.Entry(imp, textvariable=self.title_var, bg=BG_DARK, fg=TEXT_WHITE, insertbackground=TEXT_WHITE, width=18).pack(side="left", padx=6)
        tk.Label(imp, text="Format:", bg=CARD_BG, fg=TEXT_MUTED).pack(side="left")
        fmt = ttk.Combobox(imp, textvariable=self.stereo_var, values=("AUTO", "VR360_MONO", "VR360_SBS", "VR360_OU", "VR180_SBS"), width=12, state="readonly")
        fmt.pack(side="left", padx=6)
        self._btn(imp, "Import URL & Enhance", self._import_exp_url, bg=EMERALD_BG, border=EMERALD_HI).pack(side="left", padx=4)

        self.exp_tree = self._make_tree(exp_tab, ("filename", "stereo", "size", "status"))
        self.exp_tree.pack(fill="both", expand=True, padx=8, pady=6)

        e_btns = tk.Frame(exp_tab, bg=BG_DARK)
        e_btns.pack(fill="x", padx=8, pady=(0, 8))
        self._btn(e_btns, "Import Local Experience...", self._import_exp_file, bg=EMERALD_BG, border=EMERALD_HI).pack(side="left", padx=3)
        self._btn(e_btns, "Polish / Enhance Selected", self._enhance_selected_exp).pack(side="left", padx=3)
        self._btn(e_btns, "Sync Top 10 Curated Rides", self._sync_top_10).pack(side="left", padx=3)
        self._btn(e_btns, "Remove from Library", lambda: self._remove_selected("experiences")).pack(side="right", padx=3)
        self._btn(e_btns, "Delete from Disk", lambda: self._delete_selected("experiences"), bg=GARNET_DEL, fg=TEXT_WHITE, border=BORDER_SLATE).pack(side="right", padx=3)

    def _make_tree(self, parent: tk.Widget, cols: tuple[str, ...]) -> ttk.Treeview:
        tree = ttk.Treeview(parent, columns=cols, show="headings", selectmode="browse")
        tree.heading("filename", text="Filename")
        tree.heading("stereo", text="Format")
        tree.heading("size", text="Size")
        tree.heading("status", text="Status")
        tree.column("filename", width=440, anchor="w")
        tree.column("stereo", width=150, anchor="center")
        tree.column("size", width=100, anchor="e")
        tree.column("status", width=140, anchor="center")
        return tree

    def _build_footer(self) -> None:
        ftr = tk.Frame(self.root, bg=CARD_BG, highlightthickness=1, highlightbackground=BORDER_SLATE, padx=12, pady=6)
        ftr.pack(fill="x", padx=12, pady=(0, 12))
        tk.Label(ftr, textvariable=self.status_var, bg=CARD_BG, fg=TEXT_MUTED, anchor="w").pack(fill="x")

    def _run_bg(self, label: str, fn: object) -> None:
        if self._busy:
            self.status_var.set("Another task is already running — please wait.")
            return
        self._busy = True
        self.status_var.set(f"Working: {label}...")

        def _worker() -> None:
            try:
                msg = fn()  # type: ignore[operator]
                self.root.after(0, lambda: self._finish_bg(True, str(msg)))
            except Exception as exc:
                self.root.after(0, lambda: self._finish_bg(False, f"Error: {exc}"))

        threading.Thread(target=_worker, daemon=True).start()

    def _finish_bg(self, ok: bool, msg: str) -> None:
        self._busy = False
        self.status_var.set(msg)
        self.refresh_all()
        if not ok:
            messagebox.showerror("Chaos VR Companion", msg)

    def refresh_all(self) -> None:
        active = _service_is_active()
        t_state = read_tunnel_state(DEFAULT_CERT_DIR)
        t_url = str(t_state.get("tunnel_url", "")).strip()
        net_label = f"Internet: {t_url}" if t_url else "Internet: OFF"
        self.srv_var.set(f"Server: {'RUNNING' if active else 'STOPPED'}  |  {net_label}  |  Movies: {self.manager.movies_dir}  |  Rides: {self.manager.experiences_dir}")
        self._reload_tree(self.movies_tree, self.manager.list_items("movies"))
        self._reload_tree(self.exp_tree, self.manager.list_items("experiences"))

    def _reload_tree(self, tree: ttk.Treeview, rows: list[dict[str, object]]) -> None:
        for iid in tree.get_children():
            tree.delete(iid)
        for row in rows:
            status = "3D+ Enhanced" if row["enhanced"] else "Ready"
            tree.insert("", "end", values=(row["filename"], row["stereo_mode"], _fmt_size(int(row["size_bytes"])), status))

    def _selected_filename(self, kind: str) -> str | None:
        tree = self.movies_tree if kind == "movies" else self.exp_tree
        sel = tree.selection()
        if not sel:
            messagebox.showinfo("Chaos VR Companion", f"Select a file in {kind} first.")
            return None
        vals = tree.item(sel[0], "values")
        return str(vals[0]) if vals else None

    def _toggle_server(self) -> None:
        action = "stop" if _service_is_active() else "start"
        self._run_bg(f"{action} server", lambda: self._do_systemctl(action))

    def _do_systemctl(self, action: str) -> str:
        proc = subprocess.run(
            ["systemctl", "--user", action, SERVICE_NAME],
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )
        if proc.returncode != 0:
            raise RuntimeError(proc.stderr.strip() or f"systemctl {action} failed")
        return f"Companion server {action}ed."

    def _copy_pairing_uri(self) -> None:
        ips = detect_local_lan_ips()
        host = ips[0] if ips else "127.0.0.1"
        _, _, pin = ensure_pinned_tls_cert(DEFAULT_CERT_DIR, san_ips=ips)
        token = ensure_auth_token(DEFAULT_CERT_DIR)
        tunnel_url = str(read_tunnel_state(DEFAULT_CERT_DIR).get("tunnel_url", "")).strip()
        uri = build_pairing_uri(host, 8765, pin, token, tunnel_url=tunnel_url)
        self.root.clipboard_clear()
        self.root.clipboard_append(uri)
        scope = "LAN + Internet tunnel" if tunnel_url else "LAN only"
        self.status_var.set(f"Copied pairing URI ({scope}) to clipboard.")

    def _import_movie(self) -> None:
        path = filedialog.askopenfilename(title="Import Movie into Chaos VR Library")
        if not path:
            return
        self._run_bg("import movie", lambda: f"Imported {self.manager.import_movie(Path(path))['filename']}")

    def _preprocess_selected_movie(self) -> None:
        fname = self._selected_filename("movies")
        if not fname:
            return
        self._run_bg(
            f"preprocess {fname}",
            lambda: f"Baked Full-SBS 60fps: {Path(str(self.manager.preprocess_movie(fname)['sbs_out'])).name}",
        )

    def _push_selected_movie(self) -> None:
        fname = self._selected_filename("movies")
        if not fname:
            return

        def _do_push() -> str:
            res = self.manager.push_movie_to_phone_adb(fname)
            remote_dir = str(res.get("remote_dir", "phone"))
            return f"Pushed {fname} to {remote_dir} over ADB."

        self._run_bg(f"push {fname}", _do_push)

    def _import_exp_url(self) -> None:
        url = self.url_var.get().strip()
        if not url:
            messagebox.showinfo("Chaos VR Companion", "Enter a video URL first.")
            return
        title = self.title_var.get().strip()
        mode = self.stereo_var.get()
        self._run_bg(
            "import VR experience URL",
            lambda: f"Imported & enhanced: {self.manager.import_experience_url(url, title=title, stereo_mode=mode)['filename']}",
        )

    def _import_exp_file(self) -> None:
        path = filedialog.askopenfilename(title="Import Local VR Experience")
        if not path:
            return
        title = self.title_var.get().strip()
        mode = self.stereo_var.get()
        self._run_bg(
            "import VR experience file",
            lambda: f"Imported experience: {self.manager.import_experience_file(Path(path), stereo_mode=mode, title=title)['filename']}",
        )

    def _enhance_selected_exp(self) -> None:
        fname = self._selected_filename("experiences")
        if not fname:
            return
        self._run_bg(f"enhance {fname}", lambda: f"Polished {self.manager.enhance_existing_experience(fname)['filename']}")

    def _sync_top_10(self) -> None:
        self._run_bg("sync Top 10 curated rides", lambda: f"Top 10 sync: {self.manager.sync_curated_top_10()['synced']} synced.")

    def _remove_selected(self, kind: str) -> None:
        fname = self._selected_filename(kind)
        if not fname:
            return
        self.manager.remove_from_library(kind, fname)
        self.status_var.set(f"Archived '{fname}' out of {kind} library.")
        self.refresh_all()

    def _delete_selected(self, kind: str) -> None:
        fname = self._selected_filename(kind)
        if not fname:
            return
        if not messagebox.askyesno("Confirm Delete", f"Permanently delete '{fname}' and its sidecars from disk?"):
            return
        self.manager.delete_from_disk(kind, fname)
        self.status_var.set(f"Deleted '{fname}' from disk.")
        self.refresh_all()


def main() -> int:
    root = tk.Tk()
    ChaosVrCompanionApp(root)
    root.mainloop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
