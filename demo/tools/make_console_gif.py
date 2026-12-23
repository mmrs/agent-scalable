"""Builds the console showcase GIF: a title card, one captioned frame per console page, a closing card."""
import sys
from PIL import Image, ImageDraw, ImageFont

CONSOLE, LOGO, OUT = sys.argv[1], sys.argv[2], sys.argv[3]
W, H, BAR = 1200, 760, 64
BG, INK, SUB, ACCENT = (11, 16, 23), (240, 244, 250), (150, 165, 185), (91, 237, 175)
BOLD = '/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf'
REGULAR = '/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf'
TITLE, TEXT = ImageFont.truetype(BOLD, 26), ImageFont.truetype(REGULAR, 19)

PAGES = [
    ('console-login', 'Sign in', 'No password: a six-digit code by Telegram or email'),
    ('console-drawer', 'Every page, one menu away', 'Holdings, reports, transactions, calendar, settings, health and more'),
    ('console-reports', 'Reports', 'Each is built from the stored data the moment you open it'),
    ('../reports/report-projection', 'A report, inside the console', 'Lifetime profit in parts, and where the account could go'),
    ('console-holdings', 'Holdings & Watchlist', 'Every instrument with stored prices, tagged and searchable'),
    ('console-holdings-detail', 'A holding\'s history', 'Price history, a day\'s open, high, low, close, report dates'),
    ('console-holdings-day', 'The last 24 hours', 'Each cycle\'s price for 24h and 1W, hourly for 1M'),
    ('console-holdings-dark', 'Dark mode', 'Every page follows the device, or your own choice'),
    ('console-calendar', 'Calendar', 'Earnings dates and your reminders, by month'),
    ('console-settings', 'Settings', 'Every threshold, changed from the phone behind a Telegram code'),
    ('console-settings-chat', 'Who answers in Telegram', 'The chat\'s provider, a setting like any other'),
    ('console-settings-dark', 'Live, or at the next start', 'Each change says when it applies; restart from here too'),
    ('console-transactions', 'Transactions', 'Every buy, sell, deposit, dividend and tax row, filtered'),
    ('console-health', 'Health', 'Setup, process, host, database, jobs and power, live'),
    ('console-session', 'Broker session', 'Checked read-only; the read-only sign-in starts here'),
    ('console-profile', 'Browser notifications', 'Per browser: the kinds it takes, a test, a pause'),
    ('console-activity', 'Activity', 'Every sign-in, settings change and restart, on the record'),
]


def card(title, lines):
    canvas = Image.new('RGB', (W, H), BG)
    draw = ImageDraw.Draw(canvas)
    logo = Image.open(LOGO).convert('RGB').resize((132, 132), Image.LANCZOS)
    canvas.paste(logo, ((W - 132) // 2, 150))
    big = ImageFont.truetype(BOLD, 44)
    draw.text(((W - draw.textlength(title, font=big)) / 2, 318), title, font=big, fill=INK)
    small = ImageFont.truetype(REGULAR, 24)
    for i, (line, colour) in enumerate(lines):
        draw.text(((W - draw.textlength(line, font=small)) / 2, 398 + i * 40), line, font=small, fill=colour)
    return canvas


def page(name, title, sub):
    img = Image.open(f'{CONSOLE}/{name}.png').convert('RGB')
    img = img.crop((0, 0, img.width, min(img.height, int(img.width * (H - BAR) / W))))
    canvas = Image.new('RGB', (W, H), BG)
    scale = min((W - 48) / img.width, (H - BAR - 24) / img.height)
    img = img.resize((int(img.width * scale), int(img.height * scale)), Image.LANCZOS)
    canvas.paste(img, ((W - img.width) // 2, BAR + (H - BAR - img.height) // 2))
    draw = ImageDraw.Draw(canvas)
    draw.text((24, 14), title, font=TITLE, fill=INK)
    draw.text((24 + draw.textlength(title, font=TITLE) + 18, 21), sub, font=TEXT, fill=SUB)
    return canvas


frames = [card('Scalable Portfolio Agent', [('The console: control the monitor from your phone', SUB),
                                            ('Read-only. It suggests; it never trades.', ACCENT)])]
durations = [3200]
for name, title, sub in PAGES:
    frames.append(page(name, title, sub))
    durations.append(2800)
frames.append(card('Built for my own account', [('Open source for personal use', SUB),
                                                 ('All figures here are a simulated demo account', SUB)]))
durations.append(3400)
frames = [f.quantize(colors=192, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE) for f in frames]
frames[0].save(OUT, save_all=True, append_images=frames[1:], duration=durations, loop=0, optimize=True)
print('frames', len(frames))
