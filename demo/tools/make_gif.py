"""Builds the README showcase GIF from the demo images: one captioned frame per image."""
import sys
from PIL import Image, ImageDraw, ImageFont

REPO, CONSOLE, OUT = sys.argv[1], sys.argv[2], sys.argv[3]
W, H, BAR = 1200, 760, 64
BG, INK, SUB = (11, 16, 23), (240, 244, 250), (150, 165, 185)
TITLE = ImageFont.truetype('/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf', 26)
TEXT = ImageFont.truetype('/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf', 19)

FRAMES = [
    (f'{CONSOLE}/console-drawer.png', None, 'The console', 'Every page one menu away, on the desktop and the phone'),
    (f'{CONSOLE}/console-reports.png', None, 'Console · Reports', 'Each is built from the stored data the moment you open it'),
    (f'{CONSOLE}/console-holdings-detail.png', None, 'Console · Holdings', 'Every instrument with stored prices; one opens to its history'),
    (f'{CONSOLE}/console-holdings-day.png', None, 'Console · The last 24 hours', 'The price at each cycle, beside a week and a month'),
    (f'{REPO}/demo/agent/telegram-alerts.png', None, 'Telegram alerts', 'Sell and buy lines, re-alerts, watchlist moves'),
    (f'{REPO}/demo/agent/telegram-chat.png', None, 'Two-way chat', 'Ask in Telegram; every figure comes from the tools'),
    (f'{REPO}/demo/reports/report-portfolio-overview.png', 0.30, 'Portfolio overview', 'Every holding, its verdict and the arithmetic behind it'),
    (f'{REPO}/demo/reports/report-realized-pnl.png', 0.30, 'Realized P&L', 'FIFO over the full trade history'),
    (f'{REPO}/demo/reports/report-projection.png', 0.30, 'Projection', 'Lifetime P/L in parts and where it is heading'),
    (f'{REPO}/demo/reports/report-earnings-reaction.png', 0.30, 'Earnings reaction', 'The price change after each stored earnings report'),
    (f'{CONSOLE}/console-calendar.png', None, 'Console · Calendar', 'Earnings dates and your reminders, by month'),
    (f'{CONSOLE}/console-transactions.png', None, 'Console · Transactions', 'Every trade, deposit, dividend and tax row, filtered'),
    (f'{CONSOLE}/console-settings.png', None, 'Console · Settings', 'Every tunable, live or at the next start, behind a Telegram code'),
    (f'{CONSOLE}/console-holdings-dark.png', None, 'Dark mode', 'Every page follows the system theme'),
    (f'{CONSOLE}/console-health.png', None, 'Console · Health', 'Setup, process, host, database, jobs and power, live'),
    (f'{CONSOLE}/console-session.png', None, 'Console · Session', 'The broker sign-in, checked read-only'),
    (f'{REPO}/demo/agent/earnings-digest.png', None, 'Earnings digest', 'Who reports today, held names flagged'),
    (f'{CONSOLE}/console-activity.png', None, 'Console · Activity', 'Sign-ins, settings changes and the agent\'s own changes'),
    (f'{CONSOLE}/console-profile.png', None, 'Browser notifications', 'Per browser: the kinds it takes, a test, a pause'),
]


def frame(path, crop, title, sub):
    img = Image.open(path).convert('RGB')
    if crop:
        img = img.crop((0, 0, img.width, min(img.height, int(img.width * (H - BAR) / W))))
    canvas = Image.new('RGB', (W, H), BG)
    box_w, box_h = W - 48, H - BAR - 24
    scale = min(box_w / img.width, box_h / img.height)
    img = img.resize((max(1, int(img.width * scale)), max(1, int(img.height * scale))), Image.LANCZOS)
    canvas.paste(img, ((W - img.width) // 2, BAR + (H - BAR - img.height) // 2))
    draw = ImageDraw.Draw(canvas)
    draw.text((24, 14), title, font=TITLE, fill=INK)
    tw = draw.textlength(title, font=TITLE)
    draw.text((24 + tw + 18, 21), sub, font=TEXT, fill=SUB)
    return canvas


frames = [frame(*f) for f in FRAMES]
frames = [f.quantize(colors=192, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE) for f in frames]
frames[0].save(OUT, save_all=True, append_images=frames[1:], duration=2600, loop=0, optimize=True)
print('frames', len(frames))
