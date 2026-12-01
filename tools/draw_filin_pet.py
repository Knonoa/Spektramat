"""Draw Filin's sprites: one atlas of 48 px frames and the table of clips beside it.

Run with Python and Pillow. Each frame is a 48 px cell: the 40 px figure in the
middle, with room on each side for what she holds and what floats beside her.
The frames are laid out in rows of eight, and the table written to res/values
says where each clip starts and how long each of its frames stays. The app reads
both, so the picture and its timing stay together.
"""

from pathlib import Path

from PIL import Image, ImageDraw


ROOT = Path(__file__).resolve().parents[1]
CELL = 48
PAD = 4
COLUMNS = 8
INK = '#211929'
HAIR_SHADE = '#382333'
HAIR = '#693e45'
HAIR_LIGHT = '#a76559'
SKIN = '#ffe0be'
SKIN_SHADE = '#edaa8f'
MOUTH = '#b5625a'
CREAM = '#fff1d6'
LACE = '#cbb2ab'
UNIFORM = '#514058'
UNIFORM_LIGHT = '#78576a'
GOLD = '#ffd18a'
BLUE = '#9ec7e8'
SHADOW = (33, 26, 38, 150)


# ---------------------------------------------------------------- the figure

def figure(eyes='open', mouth=None, film='hold', lit=False, head=(0, 0), hands=None, lift=0):
    """The maid in one pose, on a transparent cell.

    eyes:   open, blink, happy, soft, sad, left, right, up
    mouth:  none, or smile, open, wide, flat, o, frown
    film:   none, hold (in front of the apron), lift (raised a little, at work)
    head:   how far the head is moved from its place, (x, y)
    hands:  none, wave (one raised beside the head), cheer (both), write (a notebook and a pen),
            hold (both on the film)
    lift:   how far the whole figure is raised off the cell's floor, for the jump
    """
    body = Image.new('RGBA', (40, 40))
    p = ImageDraw.Draw(body)
    poly, rect, line, dot = p.polygon, p.rectangle, p.line, p.point
    hx, hy = head

    def pts(points):
        return [(x + hx, y + hy) for x, y in points]

    # Bob, with tapered side locks and a stepped outline. It is behind the dress, so it moves with the head.
    poly(pts([(15, 3), (25, 3), (25, 4), (29, 4), (29, 6), (32, 6),
              (32, 9), (34, 9), (34, 15), (35, 15), (35, 23), (36, 23),
              (36, 27), (33, 27), (33, 29), (7, 29), (7, 27), (4, 27),
              (4, 24), (5, 24), (5, 14), (6, 14), (6, 9), (8, 9), (8, 6),
              (11, 6), (11, 4), (15, 4)]), INK)
    poly(pts([(11, 7), (28, 6), (30, 8), (33, 11), (34, 24), (35, 26),
              (30, 27), (9, 27), (6, 26), (7, 13), (9, 9)]), HAIR_SHADE)

    # A sleeve reaching up is behind the dress; the hand is drawn after the face.
    if hands in ('wave', 'cheer'):
        sleeve(p, right=True)
    if hands == 'cheer':
        sleeve(p, right=False)

    # Dress, puff sleeves, and an apron with a scalloped hem.
    poly([(15, 25), (25, 25), (25, 27), (30, 27), (30, 29), (32, 29),
          (32, 33), (31, 33), (31, 35), (33, 35), (33, 38), (7, 38),
          (7, 35), (9, 35), (9, 33), (8, 33), (8, 30), (10, 30), (10, 28),
          (15, 28)], INK)
    poly([(15, 27), (25, 27), (30, 29), (31, 32), (30, 34), (32, 36),
          (32, 37), (8, 37), (8, 36), (10, 34), (9, 32), (10, 30)], UNIFORM)
    line([(10, 31), (12, 29), (14, 29)], UNIFORM_LIGHT)
    line([(26, 29), (28, 29), (30, 31)], UNIFORM_LIGHT)
    poly([(15, 28), (18, 28), (20, 30), (22, 28), (25, 28), (25, 32),
          (27, 36), (27, 37), (13, 37), (13, 36), (15, 32)], CREAM)
    for x in range(14, 27, 2):
        dot((x, 37), LACE)

    # Ears, face and fringe.
    rect((9 + hx, 17 + hy, 30 + hx, 21 + hy), SKIN_SHADE)
    poly(pts([(11, 12), (28, 12), (29, 14), (29, 22), (27, 24), (25, 25),
              (22, 25), (22, 27), (18, 27), (18, 25), (14, 25), (11, 23),
              (10, 21), (10, 15)]), SKIN_SHADE)
    poly(pts([(11, 12), (27, 12), (29, 15), (29, 20), (28, 22), (25, 24),
              (15, 24), (12, 22), (11, 20)]), SKIN)
    poly(pts([(10, 14), (10, 10), (13, 7), (26, 7), (30, 9), (32, 13),
              (32, 19), (31, 21), (29, 18), (29, 15), (27, 15), (27, 14),
              (25, 14), (25, 12), (23, 14), (23, 15), (20, 16), (20, 14),
              (21, 12), (18, 14), (16, 16), (13, 16), (13, 15), (12, 17),
              (11, 20), (9, 21)]), HAIR)
    line(pts([(10, 13), (12, 11), (15, 10), (18, 10)]), HAIR_LIGHT)
    line(pts([(23, 10), (26, 10), (28, 11)]), HAIR_LIGHT)
    line(pts([(8, 16), (8, 21), (7, 24), (7, 25), (9, 25)]), HAIR)
    line(pts([(32, 16), (32, 22), (33, 25), (31, 25)]), HAIR)

    # Cream maid headpiece, copper hairpin, eyes and warm blush.
    poly(pts([(8, 8), (9, 6), (11, 6), (11, 4), (14, 4), (14, 2), (17, 2),
              (17, 3), (19, 3), (19, 1), (22, 1), (22, 3), (24, 3), (24, 2),
              (27, 2), (27, 4), (29, 4), (29, 6), (31, 6), (32, 8), (31, 9),
              (29, 8), (26, 7), (23, 6), (16, 6), (13, 7), (10, 9), (8, 9)]), INK)
    poly(pts([(9, 8), (10, 7), (12, 7), (12, 5), (15, 5), (15, 3), (16, 3),
              (16, 4), (20, 4), (20, 2), (21, 2), (21, 4), (25, 4), (25, 3),
              (26, 3), (26, 5), (28, 5), (28, 7), (30, 7), (31, 8),
              (27, 7), (24, 6), (16, 6), (13, 7), (10, 8)]), CREAM)
    for x, y in [(10, 8), (13, 7), (16, 6), (20, 6), (24, 6), (27, 7), (30, 8)]:
        dot((x + hx, y + hy), LACE)
    line(pts([(28, 12), (30, 14)]), GOLD)
    draw_eyes(p, eyes, hx, hy)
    line(pts([(12, 22), (14, 22)]), SKIN_SHADE)
    line(pts([(26, 22), (28, 22)]), SKIN_SHADE)
    line(pts([(19, 22), (20, 23), (21, 22)]), HAIR_LIGHT)

    # The neck ribbon, and the mouth below it.
    poly(pts([(16, 27), (19, 28), (20, 29), (21, 28), (24, 27), (24, 30),
              (21, 30), (20, 29), (19, 30), (16, 30)]), HAIR)
    dot((20 + hx, 29 + hy), GOLD)
    draw_mouth(p, mouth, hx, hy)

    # Dark strip with amber frames and 135 perforations. Lift it during work.
    if film != 'none':
        y = 30 if film == 'lift' else 31
        rect((12, y, 28, y + 5), INK)
        for x in (14, 19, 24):
            rect((x, y + 2, x + 2, y + 3), '#edb56e' if lit else '#ba744b')
            dot((x, y + 1), GOLD)
            dot((x, y + 4), GOLD)
        rect((11, y + 2, 12, y + 4), SKIN_SHADE)
        rect((28, y + 2, 29, y + 4), SKIN_SHADE)
        dot((12, y + 2), SKIN)
        dot((28, y + 2), SKIN)
        if hands == 'hold':
            for x in (9, 29):
                poly([(x, y + 1), (x + 3, y + 1), (x + 3, y + 5), (x, y + 5)], INK)
                rect((x + 1, y + 2, x + 2, y + 4), SKIN)
    if lit:
        line([(36, 12), (36, 16)], GOLD)
        line([(34, 14), (38, 14)], GOLD)
        dot((36, 14), CREAM)
        dot((37, 19), '#ba744b')

    # Hands and the notebook are in front of everything.
    if hands == 'wave':
        mitten(p, 35, 18)
    if hands == 'cheer':
        mitten(p, 35, 17)
        mitten(p, 1, 17)
    if hands == 'write':
        notebook(p, pen_down=eyes == 'blink')

    cell = Image.new('RGBA', (CELL, CELL))
    cell.paste(body, (PAD, PAD - lift), body)
    return cell


def sleeve(p, right):
    """A sleeve reaching up from the puff, behind the dress."""
    pts = [(30, 29), (33, 25), (35, 23), (37, 22), (39, 22), (41, 24), (41, 27), (39, 29), (37, 29), (35, 27), (32, 31)]
    fill = [(31, 29), (34, 25), (36, 23), (38, 22), (39, 23), (40, 24), (40, 26), (39, 27), (37, 28), (35, 26), (32, 30)]
    if not right:
        pts = [(40 - x, y) for x, y in pts]
        fill = [(40 - x, y) for x, y in fill]
    p.polygon(pts, INK)
    p.polygon(fill, UNIFORM)


def mitten(p, x, y):
    """A small hand at the end of a sleeve, seven wide and eight tall, its top-left corner at (x, y)."""
    p.polygon([(x, y + 3), (x + 1, y + 1), (x + 4, y), (x + 6, y + 2), (x + 6, y + 5), (x + 4, y + 7), (x + 2, y + 7), (x, y + 5)], INK)
    p.polygon([(x + 1, y + 3), (x + 2, y + 2), (x + 4, y + 1), (x + 5, y + 2), (x + 5, y + 4), (x + 4, y + 6), (x + 2, y + 6), (x + 1, y + 4)], SKIN)


def notebook(p, pen_down):
    """A notebook on the apron and a pen that moves across it."""
    shift = 2 if pen_down else 0
    p.rectangle((6, 29, 14, 36), INK)
    p.rectangle((7, 30, 13, 35), CREAM)
    for y in (32, 34):
        p.line([(8, y), (12, y)], LACE)
    p.line([(11, 29 + shift), (15, 25 + shift)], HAIR)
    p.rectangle((10, 30 + shift, 12, 32 + shift), SKIN)


def draw_eyes(p, eyes, hx, hy):
    line, poly, dot = p.line, p.polygon, p.point
    for x in (14, 23):
        x, y = x + hx, hy
        if eyes == 'blink':
            line([(x, 19 + y), (x + 1, 20 + y), (x + 2, 20 + y), (x + 3, 19 + y)], INK)
        elif eyes in ('happy', 'sad'):
            line([(x, 20 + y), (x + 1, 19 + y), (x + 2, 19 + y), (x + 3, 20 + y)], INK)
        elif eyes == 'soft':
            line([(x, 19 + y), (x + 1, 19 + y), (x + 2, 19 + y), (x + 3, 19 + y)], INK)
        else:
            dx, dy = {'left': (-1, 0), 'right': (1, 0), 'up': (0, -1)}.get(eyes, (0, 0))
            x, y = x + dx, y + dy
            poly([(x, 18 + y), (x + 1, 17 + y), (x + 3, 17 + y), (x + 3, 20 + y),
                  (x + 2, 21 + y), (x + 1, 21 + y), (x + 1, 18 + y)], INK)
            dot((x + 2, 18 + y), CREAM)
            dot((x + 2, 20 + y), HAIR_LIGHT)
    if eyes == 'sad':
        # brows drawn up toward the middle
        dot((17 + hx, 16 + hy), INK)
        dot((22 + hx, 16 + hy), INK)


def draw_mouth(p, mouth, hx, hy):
    if not mouth:
        return
    poly, rect, dot, line = p.polygon, p.rectangle, p.point, p.line
    x, y = 19 + hx, 23 + hy
    if mouth == 'smile':
        line([(x - 1, y), (x, y + 1), (x + 1, y + 1), (x + 2, y + 1), (x + 3, y)], MOUTH)
    elif mouth == 'open':
        rect((x, y, x + 2, y), INK)
        rect((x, y + 1, x + 2, y + 1), MOUTH)
        dot((x + 1, y), CREAM)
    elif mouth == 'wide':
        rect((x, y, x + 2, y + 1), INK)
        dot((x + 1, y + 1), MOUTH)
    elif mouth == 'flat':
        line([(x, y), (x + 2, y)], MOUTH)
    elif mouth == 'o':
        rect((x + 1, y, x + 1, y + 1), MOUTH)
    elif mouth == 'frown':
        line([(x - 1, y + 1), (x, y), (x + 1, y), (x + 2, y), (x + 3, y + 1)], MOUTH)


# ---------------------------------------------------------------- what is drawn over her

MARKS = {
    'z': ['####', '..#.', '.#..', '#...', '####'],
    'z-small': ['###', '.#.', '#..', '###'],
    'question': ['##.', '..#', '.#.', '...', '.#.'],
    'exclaim': ['#', '#', '#', '.', '#'],
    'note': ['.##.', '..#.', '..#.', '..#.', '.#..', '##..'],
}


def marks(cell, *specs):
    """Letter-sized marks at given places: (name, x, y)."""
    p = ImageDraw.Draw(cell)
    for name, x, y in specs:
        for row, bits in enumerate(MARKS[name]):
            for column, bit in enumerate(bits):
                if bit == '#':
                    p.point((x + column, y + row), CREAM)
    return cell


def bubble(cell, count):
    """A speech bubble at the top right with so many dots in it."""
    p = ImageDraw.Draw(cell)
    p.rounded_rectangle((36, 0, 47, 8), radius=2, fill=INK)
    p.rounded_rectangle((37, 1, 46, 7), radius=1, fill=CREAM)
    p.polygon([(37, 7), (39, 10), (40, 7)], fill=CREAM)
    for i in range(count):
        p.rectangle((38 + 3 * i, 3, 39 + 3 * i, 4), fill=INK)
    return cell


def sparkles(cell, *places):
    """Four-pointed stars; the first is the large one."""
    p = ImageDraw.Draw(cell)
    for i, (x, y) in enumerate(places):
        reach = 3 if i == 0 else 1
        p.line([(x, y - reach), (x, y + reach)], GOLD if i == 0 else CREAM)
        p.line([(x - reach, y), (x + reach, y)], GOLD if i == 0 else CREAM)
    return cell


def sweat(cell, x, y):
    p = ImageDraw.Draw(cell)
    p.polygon([(x + 1, y), (x + 2, y + 2), (x + 2, y + 3), (x, y + 3), (x, y + 2)], BLUE)
    return cell


def progress(cell, lit):
    """Five marks along the floor; the first `lit` of them are lit."""
    p = ImageDraw.Draw(cell)
    for j in range(5):
        p.rectangle((20 + 2 * j, 45, 21 + 2 * j, 46), GOLD if j < lit else HAIR_LIGHT)
    return cell


def shadow(cell):
    p = ImageDraw.Draw(cell)
    p.rectangle((15, 45, 32, 46), SHADOW)
    return cell


# ---------------------------------------------------------------- the clips

CLIPS = []


def frame(*effects, **pose):
    """What makes one frame: the figure in a pose, with what is drawn over it."""
    def make():
        cell = figure(**pose)
        for effect in effects:
            cell = effect(cell)
        return cell
    return make


def gl(*specs):
    return lambda cell: marks(cell, *specs)


def bub(count):
    return lambda cell: bubble(cell, count)


def sp(*places):
    return lambda cell: sparkles(cell, *places)


def wet(x, y):
    return lambda cell: sweat(cell, x, y)


def sunk(rise, film, lit, count):
    """The start: she stands lower in the cell, the floor marks fill, and the strip lights up."""
    def make():
        low = Image.new('RGBA', (CELL, CELL))
        low.paste(figure(film=film, lit=lit), (0, rise))
        return progress(low, count)
    return make


def add(name, *frames):
    """A clip: its frames as (what makes it, how long it stays in ms)."""
    CLIPS.append((name, list(frames)))


# ---- idle: four small things she does when nothing is asked of her
add('idle_breathe',
    (frame(), 1500), (frame(head=(0, 1)), 420), (frame(), 900), (frame(head=(0, 1)), 420),
    (frame(), 1100), (frame(head=(0, 1)), 420), (frame(), 1500), (frame(head=(0, 1)), 420))
add('idle_blink', (frame(eyes='blink'), 130), (frame(), 60))
add('idle_look',
    (frame(eyes='left'), 900), (frame(), 180), (frame(eyes='right'), 900), (frame(), 180))
add('idle_hum',
    (frame(gl(('note', 37, 22)), eyes='happy', mouth='o'), 520),
    (frame(gl(('note', 39, 18)), eyes='happy', mouth='smile'), 520),
    (frame(gl(('note', 41, 14)), eyes='happy', mouth='o'), 520),
    (frame(gl(('note', 43, 10)), eyes='happy', mouth='smile'), 520),
    (frame(), 400))
add('idle_doze',
    (frame(gl(('z-small', 39, 20)), eyes='soft'), 1400),
    (frame(gl(('z-small', 41, 17), ('z', 37, 9)), eyes='soft', head=(0, 1)), 1400),
    (frame(gl(('z', 39, 8), ('z', 43, 15)), eyes='soft', head=(0, 1), mouth='o'), 1400),
    (frame(gl(('z-small', 40, 19)), eyes='soft'), 1400))

# ---- boot: three beginnings, then the strip is scanned until the engine answers
add('boot_rise',
    (sunk(6, 'hold', False, 0), 200), (sunk(4, 'hold', False, 0), 200), (sunk(2, 'hold', False, 0), 200),
    (sunk(0, 'hold', False, 0), 170), (sunk(0, 'lift', False, 1), 170), (sunk(0, 'lift', True, 2), 170),
    (sunk(0, 'lift', True, 3), 170), (sunk(0, 'lift', True, 5), 200))
add('boot_wake',
    (frame(eyes='blink'), 340), (frame(mouth='smile'), 160),
    (frame(sp((6, 14), (42, 26)), mouth='open'), 220),
    (frame(sp((4, 10), (44, 20), (39, 8)), eyes='happy', mouth='wide'), 240),
    (frame(sp((7, 6), (41, 4)), eyes='happy', mouth='smile'), 300))
add('boot_stretch',
    (frame(hands='cheer', eyes='happy'), 360),
    (frame(shadow, hands='cheer', eyes='happy', mouth='wide', lift=2), 380),
    (frame(hands='cheer', eyes='open', mouth='smile'), 300),
    (frame(eyes='happy', mouth='smile'), 520))
add('boot_wait',
    (frame(film='lift', lit=True), 260), (frame(film='lift'), 260),
    (frame(film='lift', lit=True, eyes='left'), 260), (frame(film='lift', lit=True, eyes='right'), 260),
    (frame(film='lift'), 260))

# ---- work: four ways of being busy
add('work_scan',
    (frame(film='lift', lit=True), 380), (frame(film='lift'), 380),
    (frame(film='lift', lit=True, eyes='left'), 380), (frame(film='lift', eyes='right'), 380))
add('work_write',
    (frame(film='none', hands='write', eyes='left'), 300), (frame(film='none', hands='write', eyes='blink'), 240),
    (frame(film='none', hands='write', eyes='left'), 300), (frame(film='none', hands='write', eyes='blink'), 240))
add('work_check',
    (frame(film='lift', lit=True, hands='hold', eyes='left'), 700), (frame(film='lift', lit=True, hands='hold', eyes='right'), 700),
    (frame(film='lift', hands='hold', eyes='left'), 240), (frame(film='lift', hands='hold'), 500))
add('work_rush',
    (frame(wet(31, 14), film='lift', lit=True), 230), (frame(wet(31, 17), film='lift', lit=True, eyes='blink'), 230),
    (frame(wet(31, 20), film='lift'), 230), (frame(wet(31, 17), film='lift', lit=True, head=(0, 1)), 230))

# ---- talk: speaking, waving and nodding
add('talk_say',
    (frame(bub(1), mouth='open'), 260), (frame(bub(2), mouth='wide', eyes='happy'), 200),
    (frame(bub(3), mouth='smile'), 260), (frame(bub(1), mouth='o'), 200),
    (frame(bub(2), mouth='open'), 220), (frame(bub(3), mouth='smile'), 380))
add('talk_wave',
    (frame(hands='wave', eyes='happy', mouth='smile'), 380), (frame(hands='wave', eyes='happy', mouth='open', head=(-1, 0)), 300),
    (frame(hands='wave', mouth='smile', head=(1, 0)), 300), (frame(hands='wave', eyes='happy', mouth='wide', head=(-1, 0)), 300),
    (frame(eyes='happy', mouth='smile'), 600))
add('talk_nod',
    (frame(mouth='open', head=(0, 1)), 220), (frame(mouth='smile'), 260),
    (frame(mouth='wide', head=(0, 1)), 220), (frame(mouth='smile'), 420))

# ---- thinking and asking: where the answer will come from
add('think_ask',
    (frame(gl(('question', 39, 8)), eyes='up', mouth='o'), 800),
    (frame(gl(('question', 39, 10)), mouth='smile'), 700),
    (frame(gl(('question', 39, 12)), eyes='up', mouth='o'), 800))
add('think_wait',
    (frame(gl(('exclaim', 40, 8)), eyes='right'), 700),
    (frame(gl(('exclaim', 40, 10)), eyes='right', mouth='o'), 900))

# ---- the answers: delight when a task is done, a setback when it is not
add('done_cheer',
    (frame(eyes='happy', mouth='smile', hands='cheer'), 260),
    (frame(shadow, sp((6, 12), (42, 10)), eyes='happy', mouth='wide', hands='cheer', lift=3), 320),
    (frame(shadow, eyes='happy', mouth='wide', hands='cheer', lift=2), 260),
    (frame(sp((4, 8), (44, 6), (40, 30)), eyes='happy', mouth='smile', hands='cheer'), 420),
    (frame(eyes='happy', mouth='smile'), 700))
add('sad_sigh',
    (frame(eyes='sad', mouth='frown'), 700), (frame(eyes='sad', mouth='frown', head=(0, 1)), 900),
    (frame(eyes='soft', mouth='flat', head=(0, 1)), 800), (frame(mouth='flat'), 500), (frame(), 400))

# What stays on screen when nothing moves, for each state: (clip, frame in it).
REST = {
    'boot': ('boot_wait', 0),
    'work': ('work_scan', 0),
    'talk': ('talk_say', 2),
    'think': ('think_ask', 1),
    'done': ('done_cheer', 4),
    'sad': ('sad_sigh', 0),
    'idle': ('idle_breathe', 0),
}


# ---------------------------------------------------------------- writing it all out

def main():
    count = sum(len(frames) for _, frames in CLIPS)
    rows = (count + COLUMNS - 1) // COLUMNS
    atlas = Image.new('RGBA', (CELL * COLUMNS, CELL * rows))
    starts, sizes, stays, names = [], [], [], []
    at = {}
    n = 0
    for name, frames in CLIPS:
        at[name] = n
        names.append(name)
        starts.append(n)
        sizes.append(len(frames))
        for make, ms in frames:
            cell = make()
            atlas.paste(cell, ((n % COLUMNS) * CELL, (n // COLUMNS) * CELL), cell)
            stays.append(ms)
            n += 1

    def array(tag, values, comment):
        lines = ['    <!-- %s -->' % comment, '    <integer-array name="%s">' % tag]
        lines += ['        <item>%d</item>' % value for value in values]
        return lines + ['    </integer-array>']

    xml = ['<?xml version="1.0" encoding="utf-8"?>',
           '<!-- Written by tools/draw_filin_pet.py together with drawable-nodpi/filin_pixel_pet.png. Do not edit by hand. -->',
           '<resources>',
           '    <!-- The clips, in order: where each starts in the atlas and how many frames it has. -->',
           '    <string-array name="filin_pet_clip_name">']
    xml += ['        <item>%s</item>' % name for name in names]
    xml += ['    </string-array>']
    xml += array('filin_pet_clip_start', starts, 'frame index of the first frame of each clip')
    xml += array('filin_pet_clip_size', sizes, 'frames in each clip')
    xml += array('filin_pet_clip_stay', stays, 'how long each frame of the atlas stays, in milliseconds, clip after clip')
    xml += array('filin_pet_rest', [at[clip] + offset for clip, offset in REST.values()],
                 'the frame shown when nothing moves, one per state: boot, work, talk, think, done, sad, idle')
    xml += ['</resources>']
    (ROOT / 'core/src/main/res/values/filin_pet_clips.xml').write_text('\n'.join(xml) + '\n', encoding='utf-8')
    target = ROOT / 'core/src/main/res/drawable-nodpi/filin_pixel_pet.png'
    target.parent.mkdir(parents=True, exist_ok=True)
    atlas.save(target, optimize=True)

    preview = ROOT / 'build/filin-pet'
    preview.mkdir(parents=True, exist_ok=True)
    scale = 5
    tile = CELL * scale
    sheet = Image.new('RGB', (COLUMNS * tile, rows * tile), '#312638')
    for i in range(count):
        x, y = (i % COLUMNS) * CELL, (i // COLUMNS) * CELL
        one = atlas.crop((x, y, x + CELL, y + CELL)).resize((tile, tile), Image.Resampling.NEAREST)
        sheet.paste(one, ((i % COLUMNS) * tile, (i // COLUMNS) * tile), one)
    sheet.save(preview / 'filin-frames.png')
    for state, (clip, _) in REST.items():
        i = names.index(clip)
        begin, length = starts[i], sizes[i]
        frames = []
        for index in range(begin, begin + length):
            x, y = (index % COLUMNS) * CELL, (index // COLUMNS) * CELL
            frames.append(atlas.crop((x, y, x + CELL, y + CELL)).resize((tile, tile), Image.Resampling.NEAREST))
        frames[0].save(preview / ('filin-%s.gif' % state), save_all=True, append_images=frames[1:],
                       duration=stays[begin:begin + length], loop=0, disposal=2)
    print('%d frames in %d clips, atlas %dx%d' % (count, len(CLIPS), atlas.width, atlas.height))


if __name__ == '__main__':
    main()
