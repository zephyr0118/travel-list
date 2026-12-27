"""Optional desktop companion. Never runs a server or reads another profile."""
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import re
import subprocess
import tkinter as tk
from tkinter import ttk, filedialog, messagebox

from selected_notes import DesktopSource, STATUS, selected, snapshot, candidate_facts, remove_private


class Window:
    def __init__(self, root, source):
        self.root = root
        self.source = source
        self.pool = ThreadPoolExecutor(1)
        self.operation = None
        self.active = None
        self.selected = {}
        self.hits = []
        root.title("沿途旅行 · 选取小红书笔记")
        root.minsize(660, 610)
        root.geometry("820x740")
        root.configure(bg="white")
        s = ttk.Style()
        s.theme_use("clam")
        s.configure(".", font=("Microsoft YaHei UI", 10), background="white",
                    foreground="#152a36", bordercolor="#dee8eb", padding=4)
        s.configure("TButton", background="#eef5f7", padding=(11, 7), borderwidth=0)
        s.configure("Primary.TButton", background="#006c89", foreground="white", padding=(15, 8))
        s.map("Primary.TButton", background=[("active", "#005d79")])
        root.columnconfigure(0, weight=1)
        root.rowconfigure(4, weight=3)
        root.rowconfigure(6, weight=3)
        self.status = tk.StringVar(value="只读模式。请本人登录独立浏览器。这里不会保存账号或导出登录信息。")
        self.query = tk.StringVar()
        self.headline = tk.StringVar(value="等你选择一篇笔记")
        self.counter = tk.StringVar(value="已选 0 篇")
        def band(row):
            frame = ttk.Frame(root)
            frame.grid(column=0, row=row, sticky="ew", padx=20, pady=3)
            return frame
        top = band(0)
        ttk.Label(top, text="把灵感带到沿途", font=("Microsoft YaHei UI", 18, "bold")).pack(side="left")
        ttk.Button(top, text="打开登录浏览器", command=self.login).pack(side="right", padx=4)
        ttk.Button(top, text="检查登录", command=lambda: self.work(self.source.check, self.show_status)).pack(side="right")
        ttk.Label(root, textvariable=self.status, wraplength=700, foreground="#355e6b").grid(
            column=0, row=1, sticky="ew", padx=24)
        row = band(2)
        ttk.Entry(row, textvariable=self.query).pack(side="left", fill="x", expand=True, padx=(0, 7))
        ttk.Button(row, text="搜旅行关键词", command=self.search).pack(side="left", padx=3)
        ttk.Button(row, text="读粘贴的分享", command=self.share).pack(side="left", padx=3)
        tools = band(3)
        ttk.Label(tools, text="搜索结果", font=("Microsoft YaHei UI", 11, "bold")).pack(side="left")
        ttk.Button(tools, text="读取选中篇", command=self.read).pack(side="right")
        self.listbox = tk.Listbox(root, selectmode=tk.SINGLE, height=5, font=("Microsoft YaHei UI", 11),
                selectbackground="#def2f7", selectforeground="#124558", highlightthickness=1, bd=0,
                highlightbackground="#d2e3e7", exportselection=False)
        self.listbox.grid(row=4, column=0, sticky="nsew", padx=26)
        self.listbox.bind("<Double-Button-1>", lambda _: self.read())
        ttk.Label(root, textvariable=self.headline, font=("Microsoft YaHei UI", 11, "bold"),
                  wraplength=700).grid(column=0, row=5, sticky="ew", padx=22, pady=(8, 4))
        self.editor = tk.Text(root, wrap="word", height=6, font=("Microsoft YaHei UI", 11),
                  padx=10, pady=10, highlightthickness=1, bd=0, highlightbackground="#d2e3e7")
        self.editor.grid(column=0, row=6, sticky="nsew", padx=26)
        ttk.Label(root, text="只保留有权使用的旅行事实，改写成自己的要点。不会保存原图、评论或笔记全文。",
                  wraplength=660).grid(column=0,row=7,sticky="ew",padx=22,pady=5)
        actions = band(8)
        ttk.Label(actions, textvariable=self.counter).pack(side="left")
        ttk.Button(actions, text="断开并清空", command=self.disconnect).pack(side="left", padx=3)
        ttk.Button(actions, text="撤回上篇", command=self.undo).pack(side="left", padx=3)
        ttk.Button(actions, text="保存到文件", command=self.export).pack(side="right", padx=3)
        ttk.Button(actions, text="加入这篇", style="Primary.TButton", command=self.add).pack(side="right", padx=3)
        ttk.Label(root, text="在手机「导入行程 → 从笔记选路线」选择保存的文件，核对后再发送。",
                  wraplength=680).grid(column=0, row=9, sticky="ew", padx=22,pady=(0, 14))
        root.protocol("WM_DELETE_WINDOW", self.close)

    def show_status(self, status):
        self.status.set(STATUS.get(status, STATUS["unavailable"]))

    def work(self, task, callback):
        if self.operation is not None:
            self.status.set("正在处理上一次选择，请稍候。")
            return
        self.status.set("正在用本机只读工具查看…")
        job = self.operation = self.pool.submit(task)
        def complete():
            if self.operation is not job:
                return
            if not job.done():
                self.root.after(100, complete)
                return
            self.operation = None
            try:
                callback(job.result())
            except Exception:
                self.show_status("unavailable")
        self.root.after(100, complete)

    def login(self):
        def launch():
            self.source.close()
            subprocess.Popen([str(self.source.browser), "--user-data-dir="+str(self.source.profile),
                              "--no-first-run", "https://www.xiaohongshu.com/explore"],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            return "login_required"
        self.work(launch, self.show_status)

    def search(self):
        term = self.query.get().strip()
        def populate(result):
            self.show_status(result["status"])
            self.listbox.delete(0, "end")
            self.hits = result.get("items", [])
            for n, item in enumerate(self.hits):
                title = remove_private(item.get("title"))[:96] or "无标题笔记"
                self.listbox.insert("end", f" {n+1}.   {title}")
            if not self.hits and result["status"]=="ready":
                self.status.set("本次没有找到可读取的笔记。")
        self.work(lambda: self.source.search(term), populate)

    def read(self):
        rows = self.listbox.curselection()
        if rows:
            ident = self.hits[rows[0]]["id"]
            self.work(lambda: self.source.select(note_id=ident), self.focus)
        else:
            self.show_status("not_selected")

    def share(self):
        link = self.query.get()
        self.query.set("")
        self.work(lambda: self.source.select(link=link), self.focus)

    def focus(self, result):
        self.active = None
        self.show_status(result["status"])
        self.editor.delete("1.0", "end")
        self.headline.set("等你选择一篇笔记")
        if result["status"]=="ready" and result.get("items"):
            self.active = result["items"][0]
            self.headline.set(remove_private(self.active.get("title"))[:90] or "为这篇写一段自己的摘要")
            facts = candidate_facts(self.active)
            self.editor.insert("1.0", facts)
            self.status.set("请核对并改写要点。" if facts else "没有适合摘取的短句，请写下你的要点。")

    def add(self):
        if not self.active:
            self.show_status("not_selected")
            return
        try:
            item = selected(self.active, self.editor.get("1.0", "end"))
            if len(self.selected) >= 32 and item["url"] not in self.selected:
                raise ValueError("请先保存已选的 32 篇。")
            self.selected[item["url"]] = item
            self.counter.set(f"已选 {len(self.selected)} 篇")
            self.status.set("已加入本地选择。可以继续查找或保存。")
        except ValueError as exc:
            self.status.set(str(exc))

    def undo(self):
        if self.selected:
            self.selected.popitem()
            self.counter.set(f"已选 {len(self.selected)} 篇")

    def export(self):
        try:
            data = snapshot(self.selected.values())
            target = filedialog.asksaveasfilename(defaultextension=".json", initialfile="沿途笔记.json",
                    filetypes=[("沿途笔记", "*.json")], initialdir=self.source.program.parent)
            if target:
                Path(target).write_text(data,encoding="utf-8")
                self.status.set("已保存选中笔记的要点和出处。请使用自己信任的方式传到手机。")
        except (ValueError, OSError):
            self.status.set("请选择至少一篇笔记并保存到可写目录。")

    def disconnect(self):
        self.operation = None
        self.query.set("")
        self.selected.clear()
        self.counter.set("已选 0 篇")
        self.hits.clear()
        self.listbox.delete(0, "end")
        self.focus({"status": "unavailable"})
        self.work(self.source.close, lambda _: self.status.set(
            "已断开并清空本次内容。独立浏览器仍可能保留登录。可打开该浏览器退出账号并清除网站数据。"))

    def close(self):
        self.operation = None
        self.pool.submit(self.source.close)
        self.pool.shutdown(wait=False)
        self.root.destroy()


if __name__ == "__main__":
    here = Path(__file__).resolve().parent
    candidates = [os.environ.get("ALONG_BROWSER"), *[
        str(Path(os.environ.get(folder, ""))/name) for folder in ("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA")
        for name in (r"Google\Chrome\Application\chrome.exe",r"Microsoft\Edge\Application\msedge.exe")]]
    browser = next((b for b in candidates if b and Path(b).is_file()), None)
    root = tk.Tk()
    if browser and (here/"reader.exe").is_file():
        home = Path(os.environ.get("ALONG_READER_HOME", str(here/"along-note-profile")))
        Window(root, DesktopSource(here/"reader.exe", home, browser))
        root.mainloop()
    else:
        root.withdraw()
        messagebox.showerror("沿途笔记", "需要只读程序 reader.exe 与本机 Chrome 或 Edge。请查看随附说明。")
        root.destroy()

