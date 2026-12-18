"""Local proofing desk for the host-only CanonCGT prototype. No listener or uploads."""

from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from datetime import datetime
import io
import os
from pathlib import Path
from types import SimpleNamespace
import tkinter as tk
from tkinter import filedialog, font, messagebox

from PIL import Image, ImageCms, ImageOps, ImageTk

ROOT = Path(__file__).resolve().parents[2]
DIST = ROOT / 'dist/ColorMatch'
REPO = DIST / 'CanonCGT'
EXAMPLES = DIST / 'examples'
MAX_EDGE = 960
BG, PANEL, WELL, LINE = '#141519', '#1f2126', '#0c0e11', '#353941'
FG, SOFT, GOLD = '#f0eee9', '#b5b9c3', '#ffca80'
FONT = 'Microsoft YaHei UI'
IMAGES = [('SDR 照片', '*.jpg *.jpeg *.png')]


def verifier():
    for path in (ROOT / 'build/color-match/verify_lut.exe', DIST / 'verify_lut.exe'):
        if path.is_file():
            return path
    raise FileNotFoundError('缺少 dist/ColorMatch/verify_lut.exe，可运行 tools/color_match/run_verify_lut.ps1 编译。')


def preview_photo(path, edge=MAX_EDGE):
    # Display the selection without importing torch. Analysis still validates and
    # decodes the original with match.read_rgb, never this display image.
    with Image.open(path, formats=('JPEG', 'PNG')) as src:
        if (min(src.size) < 16 or src.width * src.height > 64_000_000 or getattr(src, 'n_frames', 1) != 1
                or src.mode not in ('RGB', 'L') or 'transparency' in src.info):
            raise ValueError('请选择不超过 6400 万像素的单帧、不透明 SDR 照片。')
        profile = src.info.get('icc_profile')
        if edge < MAX_EDGE:  # Only the reference strip uses reduced JPEG decoding.
            src.draft('RGB', (edge, edge))
            src.thumbnail((edge, edge))
        img = ImageOps.exif_transpose(src)
        if profile:
            img = ImageCms.profileToProfile(img, ImageCms.ImageCmsProfile(io.BytesIO(profile)),
                                            ImageCms.createProfile('sRGB'), outputMode='RGB')
        img.thumbnail((edge, edge), Image.Resampling.LANCZOS)
        return img.convert('RGB')


def thumbnails(paths):
    images = []
    for path in paths:
        try:
            images.append(ImageOps.fit(preview_photo(path, 96), (51, 48)))
        except (OSError, ValueError, Image.DecompressionBombError, ImageCms.PyCMSError):
            continue  # Analysis still checks every reference, including missing thumbnails.
    return images


def view(code):
    import numpy as np
    return Image.fromarray(np.rint(np.clip(code, 0, 1) * 255).astype('uint8'))


class Desk:
    def __init__(self, root):
        self.root = root
        root.title('Spektramat   /   参考图追色 · 本机实验室')
        root.configure(bg=BG)
        width, height = min(root.winfo_screenwidth() - 48, 1120), min(root.winfo_screenheight() - 92, 780)
        root.geometry(f'{width}x{height}')
        root.minsize(min(width, 680), min(height, 480))
        self.pool = ThreadPoolExecutor(max_workers=1)
        self.jobs = {}
        self.closed = False
        self.model = self.draft = self.source = self.style = self.last_dir = None
        self.before = self.after = self.setting = self.graded = None
        self.pending = None
        self.scaled = {}
        self.original = False
        self.preview_error = False
        self.refs = []
        self.thumbs = []
        self.busy = False
        self.split = .38
        self.keep = tk.BooleanVar(value=True)
        self.strength = tk.IntVar(value=60)
        self.full = tk.BooleanVar(value=True)
        self.status = tk.StringVar(value='选择待修照片，再选择 1–12 张风格相近的参考图。')
        self.actions = []
        bar = tk.Frame(root, bg=BG)
        bar.pack(side='top', fill='x', padx=18, pady=8)
        self.note = font.Font(root=root, family=FONT, size=-12)
        tk.Label(bar, text='SPEKTRAMAT   /   追色', font=(FONT, -16, 'bold'), fg=GOLD, bg=BG).pack(side='left')
        tk.Label(bar, text='本机处理   ·   SDR  sRGB', font=self.note, fg=SOFT, bg=BG).pack(side='right')
        footer = tk.Frame(root, bg=BG)
        footer.pack(side='bottom', fill='x', padx=18, pady=8)
        self.save = self.button(footer, '导出照片与 LUT', self.save_as, strong=True)
        self.save.pack(side='right')
        if os.name == 'nt':
            self.open = self.button(footer, '上次导出', lambda: os.startfile(self.last_dir))
            self.open.pack(side='right', padx=6)
        status = tk.Label(footer, textvariable=self.status, anchor='w', justify='left', width=1, height=2,
                          bg=BG, fg=SOFT, font=self.note)
        status.pack(side='left', fill='x', expand=True)
        status.bind('<Configure>', lambda e: status.config(wraplength=max(1, e.width - 10)))
        control = tk.Frame(root, bg=PANEL, width=258)
        control.pack(side='right', fill='y', padx=(0, 18))
        control.pack_propagate(False)
        self.bar = tk.Frame(control, bg=PANEL)
        self.bar.pack(fill='both', expand=True, padx=14, pady=8)
        self.button(self.bar, '01    选择待修照片', self.choose_source).pack(fill='x')
        self.source_name = self.label('未选择照片')
        self.button(self.bar, '02    选择参考图  ·  可多选', self.choose_refs).pack(fill='x', pady=(8, 0))
        self.refs_name = self.label('也可以读取保存的风格')
        self.strip = tk.Canvas(self.bar, bg=PANEL, width=230, height=48, highlightthickness=0)
        self.strip.pack(fill='x', pady=4)
        row = tk.Frame(self.bar, bg=PANEL)
        row.pack(fill='x')
        self.button(row, '读取风格', self.choose_style).pack(side='left', expand=True, fill='x')
        self.button(row, '试用样张', self.sample).pack(side='right', expand=True, fill='x', padx=(6, 0))
        self.bar.bind('<Configure>', lambda e: self.fit_strip(e.height, row))
        self.go = self.button(self.bar, '开始追色', self.start, strong=True)
        self.go.pack(fill='x', pady=(10, 2))
        self.level = self.label('追色强度   60%')
        self.slider = tk.Scale(self.bar, from_=0, to=100, orient='horizontal', showvalue=False, variable=self.strength,
                               command=self.adjust, bg=PANEL, fg=FG, activebackground=GOLD, troughcolor=WELL,
                               borderwidth=0, highlightthickness=0, sliderlength=15, width=13)
        self.slider.pack(fill='x', pady=(0, 6))
        self.check('保留原片明暗', self.keep, self.adjust)
        self.check('另存原尺寸 PNG', self.full, None)
        self.label('拖动分界线对比  ·  按住空格看原图')
        self.canvas = tk.Canvas(root, bg=WELL, highlightthickness=0)
        self.canvas.pack(side='left', fill='both', expand=True, padx=(18, 10))
        self.canvas.bind('<Configure>', lambda _: self.draw())
        for event in ('<Button-1>', '<B1-Motion>'):
            self.canvas.bind(event, self.move)
        # Widget bindings run before Tk's Button/Checkbutton class bindings.
        for widget in (root, *self.actions, self.slider):
            widget.bind('<KeyPress-space>', lambda _: self.hold_original(True))
            widget.bind('<KeyRelease-space>', lambda _: self.hold_original(False))
        for widget in self.actions:
            widget.bind('<Return>', lambda e: e.widget.invoke())
        root.bind('<FocusOut>', lambda _: self.hold_original(False))
        root.protocol('WM_DELETE_WINDOW', self.close)
        self.enable()

    def label(self, text):
        w = tk.Label(self.bar, text=text, anchor='w', bg=PANEL, fg=SOFT, font=self.note)
        w.pack(fill='x', pady=2)
        return w

    def fit_strip(self, height, row):
        # Give up the thumbnail strip before clipping controls on short screens.
        needed = self.bar.winfo_reqheight()
        if self.strip.winfo_manager():
            if height < needed:
                self.strip.pack_forget()
        elif height >= needed + self.strip.winfo_reqheight() + 8:
            self.strip.pack(fill='x', pady=4, before=row)

    def compact(self, name):
        if self.note.measure(name) <= 224:
            return name
        for n in range(min(24, len(name) // 2), 0, -1):
            text = name[:n] + '…' + name[-n:]
            if self.note.measure(text) <= 224:
                return text
        return '…'

    def check(self, title, variable, command):
        w = tk.Checkbutton(self.bar, text=title, variable=variable, command=command, anchor='w', bg=PANEL,
                           fg=FG, activebackground=PANEL, activeforeground=GOLD, selectcolor=WELL,
                           font=(FONT, -13), highlightthickness=0)
        w.pack(fill='x', pady=1)
        self.actions.append(w)

    def button(self, parent, text, command, strong=False):
        w = tk.Button(parent, text=text, command=command, font=(FONT, -13, 'bold' if strong else 'normal'),
                      relief='flat', bd=0, bg=GOLD if strong else LINE, fg=WELL if strong else FG,
                      activebackground='#f6dcaf', activeforeground=WELL, padx=9, pady=5, cursor='hand2')
        self.actions.append(w)
        return w

    def enable(self):
        for w in [*self.actions, self.slider]:
            w.config(state='disabled' if self.busy else 'normal')
        if not self.source or not (self.style or self.refs):
            self.go.config(state='disabled')
        if not self.draft or 'grade' in self.jobs:
            self.save.config(state='disabled')
        if os.name == 'nt' and not self.last_dir:
            self.open.config(state='disabled')

    def choose_source(self):
        path = filedialog.askopenfilename(title='选择待修照片', filetypes=IMAGES)
        if path:
            self.source = Path(path)
            self.changed(refresh_refs=False)

    def choose_refs(self):
        paths = filedialog.askopenfilenames(title='选择 1–12 张参考图', filetypes=IMAGES)
        if len(paths) > 12:
            messagebox.showinfo('参考图', '最多 12 张。请优先选择色调一致、内容不同的照片。')
        elif paths:
            self.refs, self.style = list(map(Path, paths)), None
            self.changed(refresh_source=False)

    def choose_style(self):
        path = filedialog.askopenfilename(title='选择已保存的 style.json', filetypes=[('追色风格', '*.json')])
        if path:
            self.style, self.refs = Path(path), []
            self.changed(refresh_source=False)

    def sample(self):
        paths = [EXAMPLES / 'validation' / f'blue-{s}.png' for s in
                 ['xiaomi-redminote7-dng', 'apple-iphone12pro-dng', 'apple-iphonexs-dng']]
        photo = EXAMPLES / 'fresh/xiaomi-mi8-dng.png'
        if not all(p.is_file() for p in [photo, *paths]):
            return messagebox.showinfo('样张不可用', '这台电脑没有本地测试集，请选择自己的照片。')
        self.source, self.refs, self.style = photo, paths, None
        self.changed()
        self.start()

    def changed(self, *, refresh_source=True, refresh_refs=True):
        self.cancel('grade')
        self.draft = self.after = self.graded = self.setting = self.pending = None
        self.scaled.clear()
        if refresh_source:
            self.before = None
            self.preview_error = False
            source = self.source
            self.source_name.config(text=self.compact(source.name) if source else '未选择照片')
            self.cancel('source')
            if source:
                self.submit(lambda: preview_photo(source), self.show_source, slot='source')
        if refresh_refs:
            self.cancel('strip')
            self.show_refs([])
            paths = self.refs[:4]
            if paths:
                self.submit(lambda: thumbnails(paths), self.show_refs, slot='strip')
            self.refs_name.config(text=self.compact('已选风格  ·  ' + self.style.parent.name) if self.style else
                                  f'{len(self.refs)} 张参考图' if self.refs else '请选择参考图或风格')
        if not self.source:
            self.status.set('请选择待修照片。')
        elif not (self.refs or self.style):
            self.status.set('请选择 1–12 张参考图，或读取已有风格。')
        else:
            self.status.set('按「开始追色」计算这张照片专用的映射。')
        self.enable()
        self.draw()

    def show_source(self, image):
        self.before = image
        self.draw()

    def show_refs(self, images):
        self.strip.delete('all')
        self.thumbs = [ImageTk.PhotoImage(image) for image in images]
        for i, thumb in enumerate(self.thumbs):
            self.strip.create_image(i * 57, 0, image=thumb, anchor='nw')

    def cancel(self, slot):
        if slot in self.jobs:
            task, timer = self.jobs.pop(slot)
            self.root.after_cancel(timer)
            if task is not None:
                task.cancel()  # If already running, its result will no longer reach Tk.

    def submit(self, fn, done, message=None, *, slot='work', delay=0):
        # One pending request per slot. Only analysis and export lock the controls.
        self.cancel(slot)
        if message:
            self.busy = True
            self.enable()
            self.status.set(message)

        def poll(task=None):
            if self.closed:
                return
            if task is None:
                task = self.pool.submit(fn)
            if not task.done():
                self.jobs[slot] = task, self.root.after(25, poll, task)
                return
            del self.jobs[slot]
            if message:
                self.busy = False
            try:
                done(task.result())
            except Exception as err:
                if slot == 'source':
                    self.preview_error = True
                    self.draw()
                else:
                    self.status.set('操作未完成，原图没有改动。')
                    messagebox.showerror('追色未完成', str(err))
            if slot == 'grade':
                self.pending = None
            if message or slot == 'grade':
                self.enable()
        self.jobs[slot] = None, self.root.after(delay, poll)

    def start(self):
        if self.busy or not self.source or not (self.refs or self.style):
            return
        args = SimpleNamespace(source=self.source, refs=self.refs, style=self.style, size=33, max_edge=MAX_EDGE,
                               refine=True)
        keep, strength = self.keep.get(), self.strength.get()

        def compute():
            args.engine = verifier()
            if not (REPO / 'pretrained/SSL_updated_251111.pth').is_file():
                raise FileNotFoundError('请先在 dist/ColorMatch/CanonCGT 下准备模型源码与 pretrained/SSL_updated_251111.pth。')
            import match
            if self.model is None:
                self.device = 'cuda' if match.torch.cuda.is_available() else 'cpu'
                if self.device == 'cpu':
                    match.torch.set_num_threads(min(match.torch.get_num_threads(), 6))
                self.model = match.load_model(REPO, self.device)
            draft = match.analyze(self.model, args, self.device)
            before = view(draft.source)
            after = view(draft.preview(keep, strength / 100)) if strength else before
            return draft, before, after

        def done(result):
            self.cancel('source')
            self.cancel('grade')
            self.pending = None
            self.draft, self.before, self.after = result
            self.setting, self.graded = (keep, strength), self.after
            self.draw()
            draft = self.draft
            warn = draft.report['warnings']
            self.status.set(f'{draft.style.count} 张参考  ·  {self.device.upper()}  ·  ' +
                            ('已合并重复参考。' if len(args.refs) > draft.style.count else '') +
                            ('参考风格差异较大，建议试单张。' if any('opposite' in w for w in warn) else '') +
                            ('已用相对光谱微调' if draft.report['spectral_refinement'] else '仅用神经预测'))
        self.submit(compute, done, '正在本机分析照片，首次载入模型需要几秒钟…')

    def adjust(self, *_):
        keep, strength = self.keep.get(), self.strength.get()
        self.level.config(text=f'追色强度   {strength}%')
        draft = self.draft
        if not draft or self.pending == (keep, strength):
            return
        # Zero and restoring the previous setting need no pixel math.
        if not strength or self.setting == (keep, strength):
            self.cancel('grade')
            self.pending = None
            image = self.graded if strength else self.before
            if self.after is not image:
                self.after = image
                self.draw()
            self.enable()
            return

        def done(image):
            self.setting, self.graded = (keep, strength), image
            self.after = image
            self.draw()

        self.pending = keep, strength
        self.save.config(state='disabled')
        self.submit(lambda: view(draft.preview(keep, strength / 100)), done, slot='grade', delay=65)

    def hold_original(self, held):
        if self.original != held:
            self.original = held
            if self.draft:
                self.draw()
        return 'break'

    def move(self, event):
        if self.draft and not self.original:
            self.split = max(0., min(1., (event.x - self.left) / self.width))
            self.draw()

    def resized(self, name, image, size):
        cached, scaled = self.scaled.get(name, (None, None))
        if cached is not image or scaled.size != size:
            scaled = image.resize(size, Image.Resampling.BILINEAR)
            self.scaled[name] = image, scaled
        return scaled

    def draw(self, original=False):
        c = self.canvas
        w, h = c.winfo_width(), c.winfo_height()
        c.delete('all')
        if self.before is None:
            title, hint = '参考图追色', '无需选择胶片型号   /   照片不会上传'
            if self.source:
                title, hint = '正在读取原片…', ''
            if self.preview_error:
                title, hint = '无法预览原片', '请检查图片和 ICC 配置，选择 SDR JPEG 或 PNG。'
            c.create_text(w//2, h//2 - 18, text=title, font=(FONT, -26, 'bold'), fill=FG)
            c.create_text(w//2, h//2 + 25, text=hint, font=(FONT, -14), fill=SOFT, width=max(1, w-20))
            return
        ratio = min(w / self.before.width, h / self.before.height)
        size = (max(1, round(ratio * self.before.width)), max(1, round(ratio * self.before.height)))
        self.width, height = size
        self.left, y = (w - self.width)//2, (h - height)//2
        cut = self.width if original or self.original or not self.draft else round(self.width * self.split)
        if cut == self.width or self.after is self.before:
            im = self.resized('before', self.before, size)
        else:
            im = self.resized('after', self.after, size)
            if cut:
                im = im.copy()
                im.paste(self.resized('before', self.before, size).crop((0, 0, cut, height)), (0, 0))
        self.photo = ImageTk.PhotoImage(im)
        c.create_image(self.left, y, image=self.photo, anchor='nw')
        x = self.left + cut
        if 0 < cut < self.width:
            c.create_line(x, y, x, y+height, fill='white', width=2)
            c.create_oval(x-12, h//2-12, x+12, h//2+12, fill=FG, outline='')
            c.create_text(x, h//2-1, text='‹ ›', font=(FONT, -14, 'bold'), fill=BG)
        for visible, pos, name in [(cut > 80, self.left+38, '原图'),
                                   (self.width-cut > 80, self.left+self.width-38, '追色')]:
            if visible:
                c.create_rectangle(pos-27, y+12, pos+27, y+39, fill=BG, outline='')
                c.create_text(pos, y+25, text=name, fill=FG, font=(FONT, -13))

    def save_as(self):
        if self.busy or not self.draft or self.pending:
            return
        folder = filedialog.askdirectory(title='选择导出位置，将自动新建文件夹', mustexist=True)
        if not folder:
            return
        out = Path(folder) / datetime.now().strftime('Spektramat-%Y%m%d-%H%M%S-%f')
        full, keep, strength = self.full.get(), self.keep.get(), self.strength.get()/100
        draft = self.draft

        def export():
            # The build directory may have gone away since analysis.
            return replace(draft, engine=verifier()).export(out, keep, strength, full)

        def done(report):
            self.last_dir = out
            self.status.set('已导出  ·  ' + out.name + '  ·  ' + ('原尺寸 PNG、' if 'full_size' in report else '') + 'LUT 与风格')
        self.submit(export, done, '正在校验 LUT 并导出，不覆盖原图…')

    def close(self):
        if self.busy:
            return self.status.set('正在处理，请在本次计算或导出完成后关闭。')
        self.closed = True
        for slot in list(self.jobs):
            self.cancel(slot)
        self.pool.shutdown(wait=False, cancel_futures=True)
        self.root.destroy()


if __name__ == '__main__':
    window = tk.Tk()
    Desk(window)
    window.mainloop()
