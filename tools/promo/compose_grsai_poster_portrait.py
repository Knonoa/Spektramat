"""Reflow the grsai campaign into a portrait layout with authentic UI and 2D Xiaofei."""
import hashlib
import json
from PIL import Image, ImageDraw, ImageFilter, ImageOps
from compose_grsai_poster import A, B, ROOT, WHITE, AMBER, MUTED, text


def main():
    width, height = 1152, 2048
    source = B / 'grsai-poster-portrait-stage.png'
    stage = Image.open(source).convert('RGB').resize((width, height), Image.Resampling.LANCZOS)
    im = stage.convert('RGBA')
    scrim = Image.new('RGBA', im.size)
    draw = ImageDraw.Draw(scrim)
    for y in range(height):
        alpha = 50 if y < 500 else (80 if y > 1650 else 12)
        draw.line((0, y, width, y), fill=(9, 8, 14, alpha))
    im.alpha_composite(scrim)

    icon = Image.open(ROOT / 'core/src/main/res/mipmap-xxxhdpi/ic_launcher.png').convert('RGBA')
    im.alpha_composite(icon.resize((64, 64), Image.Resampling.LANCZOS), (80, 95))
    text(im, (170, 106), 'S P E K T R A M A T', 34, WHITE, True)
    text(im, (75, 235), '让暗房，', 100, WHITE, True)
    text(im, (475, 235), '听懂你。', 100, AMBER, True)
    text(im, (83, 385), '光谱胶片 × 小菲智能体', 43, WHITE)
    text(im, (85, 455), 'Your photographs. Your darkroom.', 29, MUTED)

    src = Image.open(A / 'film.jpg').convert('RGBA')
    src = ImageOps.contain(src, (464, 1012), Image.Resampling.LANCZOS)
    px, py = 78, 573
    pw, ph = src.width + 28, src.height + 28
    shadow = Image.new('RGBA', im.size)
    ImageDraw.Draw(shadow).rounded_rectangle((px - 12, py + 25, px + pw + 20, py + ph + 30), 45, fill=(0, 0, 0, 185))
    im.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(25)))
    ImageDraw.Draw(im).rounded_rectangle((px, py, px + pw, py + ph), 43, fill='#141315', outline='#8e8172', width=3)
    mask = Image.new('L', src.size)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, src.width, src.height), 28, fill=255)
    im.paste(src, (px + 14, py + 14), mask)
    character = Image.open(A / 'xiaofei-2d-fullbody.png').convert('RGBA')
    character = character.crop(character.getbbox())
    character = ImageOps.contain(character, (480, 1040), Image.Resampling.LANCZOS)
    im.alpha_composite(character, (600 + (480 - character.width) // 2, 570))

    ImageDraw.Draw(im).line((84, 1670, 1068, 1670), fill='#6e5540', width=2)
    for index, (label, detail) in enumerate([
        ('快速预览', '代理预览 · 原片完整冲印'),
        ('小菲助手', '自然语言操作 · 持续任务'),
        ('MCP 开放', '外部智能体 · 插件扩展'),
    ]):
        y = 1710 + index * 67
        text(im, (86, y + 4), f'{index + 1:02}', 24, AMBER)
        text(im, (142, y), label, 30, WHITE, True)
        text(im, (335, y + 3), detail, 27, MUTED)
    text(im, (86, 1953), 'ANDROID / GPL-3.0', 24, AMBER)
    text(im, (586, 1953), 'github.com/Knonoa/Spektramat', 25, WHITE)

    outputs = [A / f'spektramat-grsai-poster-portrait.{ext}' for ext in ('png', 'jpg')]
    im.convert('RGB').save(outputs[0])
    im.convert('RGB').save(outputs[1], quality=96, subsampling=0)
    review = im.convert('RGB')
    review.thumbnail((810, 1440))
    review.save(B / 'grsai-poster-portrait-review.jpg', quality=94)
    archive = A / 'grsai-poster-portrait-stage.jpg'
    stage.save(archive, quality=95)
    manifest = {
        'provider': 'grsai', 'model': 'nano-banana-2', 'actualSize': list(im.size),
        'prompt': '../../../tools/promo/grsai-poster-portrait-prompt.txt',
        'method': 'Generated portrait stage + authentic app screenshot + 2D Xiaofei + code typography',
        'sourceStageSha256': hashlib.sha256(source.read_bytes()).hexdigest(),
        'inputs': ['film.jpg', 'xiaofei-2d-fullbody.png', 'core/src/main/res/mipmap-xxxhdpi/ic_launcher.png'],
        'outputs': [{'file': p.name, 'bytes': p.stat().st_size, 'sha256': hashlib.sha256(p.read_bytes()).hexdigest()} for p in outputs + [archive]],
    }
    (A / 'grsai-poster-portrait-production.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding='utf-8')
    for output in outputs:
        print(output)


if __name__ == '__main__':
    main()
