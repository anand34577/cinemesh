"""Writes the CineMesh launch images as HTML into assets/src. Render them with render_html.py."""
import secrets
import sys
from pathlib import Path

import segno

OUT = Path(sys.argv[1])

MARK = """<svg viewBox="18 18 72 72" xmlns="http://www.w3.org/2000/svg">
<path d="M31,36 L79,34 M79,34 L55,83 M55,83 L31,36" stroke="#FFFFFF" stroke-opacity=".5" stroke-width="2.6" stroke-linecap="round" fill="none"/>
<path d="M46,41.5 Q46,38 49,39.7 L69.5,51.7 Q72.4,53.4 69.5,55.1 L49,67.1 Q46,68.8 46,65.3 Z" fill="#fff" stroke="#fff" stroke-width="3" stroke-linejoin="round"/>
<circle cx="31" cy="36" r="5" fill="#fff"/><circle cx="79" cy="34" r="5" fill="#fff"/><circle cx="55" cy="83" r="5" fill="#fff"/></svg>"""


def icon(path, color="currentColor"):
    return f'<svg viewBox="0 0 24 24"><path fill="{color}" d="{path}"/></svg>'


I = {
    "gear": "M19.4 13a7.6 7.6 0 0 0 0-2l2-1.6-2-3.4-2.4 1a7.4 7.4 0 0 0-1.7-1L15 3.5h-4l-.3 2.5a7.4 7.4 0 0 0-1.7 1l-2.4-1-2 3.4L6.6 11a7.6 7.6 0 0 0 0 2l-2 1.6 2 3.4 2.4-1a7.4 7.4 0 0 0 1.7 1l.3 2.5h4l.3-2.5a7.4 7.4 0 0 0 1.7-1l2.4 1 2-3.4zM13 15.5a3.5 3.5 0 1 1 0-7 3.5 3.5 0 0 1 0 7z",
    "home": "M12 3 3 10.5V21h6.5v-6h5v6H21V10.5z",
    "lib": "M4 6H2v14c0 1.1.9 2 2 2h14v-2H4zm16-4H8a2 2 0 0 0-2 2v12c0 1.1.9 2 2 2h12a2 2 0 0 0 2-2V4a2 2 0 0 0-2-2zm-8 12.5v-9l6 4.5z",
    "groups": "M12 12.75c1.63 0 3.07.39 4.24.9A2.99 2.99 0 0 1 18 16.4V18H6v-1.6c0-1.18.68-2.26 1.76-2.73A10.2 10.2 0 0 1 12 12.75zM4 13a2 2 0 1 0 0-4 2 2 0 0 0 0 4zm1.13 1.1A7 7 0 0 0 4 14c-.99 0-1.93.21-2.78.58A2 2 0 0 0 0 16.43V18h4.5v-1.61c0-.83.23-1.61.63-2.29zM20 13a2 2 0 1 0 0-4 2 2 0 0 0 0 4zm4 3.43c0-.81-.48-1.53-1.22-1.85A6.9 6.9 0 0 0 20 14c-.39 0-.76.04-1.13.1.4.68.63 1.46.63 2.29V18H24zM12 6a3 3 0 1 1 0 6 3 3 0 0 1 0-6z",
    "devices": "M4 6h18V4H4a2 2 0 0 0-2 2v11H0v3h14v-3H4zm19 2h-6a1 1 0 0 0-1 1v10a1 1 0 0 0 1 1h6a1 1 0 0 0 1-1V9a1 1 0 0 0-1-1zm-1 9h-4v-7h4z",
    "play": "M8 5.14v13.72a1 1 0 0 0 1.52.85l10.6-6.86a1 1 0 0 0 0-1.7L9.52 4.29A1 1 0 0 0 8 5.14z",
    "pause": "M7 5h3.5v14H7zm6.5 0H17v14h-3.5z",
    "close": "M18.3 5.7 12 12l6.3 6.3-1.4 1.4L10.6 13.4 4.3 19.7l-1.4-1.4L9.2 12 2.9 5.7l1.4-1.4 6.3 6.3 6.3-6.3z",
    "back10": "M12 5V1L7 6l5 5V7a6 6 0 1 1-6 6H4a8 8 0 1 0 8-8z",
    "fwd10": "M12 5V1l5 5-5 5V7a6 6 0 1 0 6 6h2a8 8 0 1 1-8-8z",
    "lock": "M18 8h-1V6A5 5 0 0 0 7 6v2H6a2 2 0 0 0-2 2v10c0 1.1.9 2 2 2h12a2 2 0 0 0 2-2V10a2 2 0 0 0-2-2zM9 6a3 3 0 0 1 6 0v2H9z",
    "cc": "M19 4H5a2 2 0 0 0-2 2v12c0 1.1.9 2 2 2h14a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2zM11 11H9.5v-.5h-2v3h2V13H11v1a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1zm7 0h-1.5v-.5h-2v3h2V13H18v1a1 1 0 0 1-1 1h-3a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1z",
    "speed": "M20.4 8.6l-1.2 1.8a8 8 0 0 1-.2 7.6H5a8 8 0 0 1 10.6-11.2l1.8-1.2A10 10 0 0 0 3.3 19a2 2 0 0 0 1.7 1h14a2 2 0 0 0 1.7-1 10 10 0 0 0-.3-10.4zm-9.8 6.8a2 2 0 0 0 2.8 0l5.7-8.5-8.5 5.7a2 2 0 0 0 0 2.8z",
    "person_add": "M15 12a4 4 0 1 0-4-4 4 4 0 0 0 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2zm9 4c-2.7 0-8 1.3-8 4v2h16v-2c0-2.7-5.3-4-8-4z",
    "sync": "M12 4V1L8 5l4 4V6a6 6 0 0 1 5.3 8.8l1.5 1.5A8 8 0 0 0 12 4zm0 14a6 6 0 0 1-5.3-8.8L5.2 7.7A8 8 0 0 0 12 20v3l4-4-4-4z",
}

STATUS = '<div class="status"><span>9:41</span><span class="icons"><i style="width:14px"></i><i style="width:18px"></i><i style="width:24px"></i></span></div>'


def nav(selected):
    tabs = [("home", "Home"), ("lib", "Library"), ("groups", "Together"), ("devices", "Friends")]
    cells = []
    for key, label in tabs:
        if key == selected:
            cells.append(f'<div class="on">{icon(I[key])}{label}</div>')
        else:
            cells.append(f'<div style="color:#6f7588">{icon(I[key])}</div>')
    return '<div class="nav">' + "".join(cells) + "</div>"


def topbar(eyebrow, title, sub):
    return f"""<div class="topbar"><div><div class="eyebrow">{eyebrow}</div><div class="title">{title}</div>
<div class="sub">{sub}</div></div><div class="gear" style="color:#a7adbd">{icon(I['gear'])}</div></div>"""


AV = {"Tomás": "#2f6f8f", "Mei": "#8a3d6b", "Daniel": "#5d6b2a", "Arjun": "#7a4a20", "You": "#4a2c6e", "Priya": "#4a2c6e"}


def avatar(name, size=40, online=False):
    dot = '<span class="dot"></span>' if online else ""
    return f'<div class="avatar" style="width:{size}px;height:{size}px;background:{AV[name]}">{name[0]}{dot}</div>'


def page(body, w, h, extra=""):
    return f"""<!doctype html><html><head><meta charset="utf-8"><link rel="stylesheet" href="ui.css">
<style>html,body{{width:{w}px;height:{h}px}}{extra}</style></head><body>{body}</body></html>"""


# ---------------------------------------------------------------- screens

def home_screen():
    posters = "".join(
        f'<div class="poster {c}" style="height:158px"><div class="k">{k}</div><div class="t">{t}</div><div class="o">{o}</div></div>'
        for c, k, t, o in [
            ("t1", "Series · 8 episodes", "Glass Orchard", "Arjun's Galaxy S23"),
            ("t3", "2019 · 1h 52m", "Monsoon Letters", "This phone"),
            ("t6", "2022 · 2h 04m", "The Lamplighter's Daughter", "Mei's Tab S9"),
        ]
    )
    friends = "".join(
        f'<div style="text-align:center;width:62px">{avatar(n, 48, True)}<div style="font-size:11px;color:#a7adbd;margin-top:6px">{n}</div></div>'
        for n in ["Tomás", "Mei", "Daniel", "Arjun"]
    )
    return f"""<div class="phone">{STATUS}<div class="screen">
{topbar("CineMesh", "Home", "312 titles from 5 phones · 3 started")}
<div class="poster t5" style="height:232px;border-radius:24px;padding:18px">
  <div class="eyebrow" style="color:#ffb48f">Continue watching</div>
  <div style="font-size:24px;font-weight:800;letter-spacing:-.02em;margin-top:4px">Harbour Lights</div>
  <div style="font-size:12px;opacity:.8;margin-top:3px">S2 E4 · 47m · Tomás's Pixel 8</div>
  <div class="bar" style="width:62%;margin-top:10px"><b style="width:38%"></b></div>
  <div style="display:flex;gap:8px;margin-top:14px"><span class="btn white">{icon(I['play'])}Resume</span>
  <span class="btn ghost">{icon(I['groups'])}Watch together</span></div>
</div>
<div class="section"><h3>Friends here</h3><a>4 ONLINE</a></div>
<div style="display:flex;gap:14px">{friends}</div>
<div class="section"><h3>Recently added</h3><a>SEE ALL</a></div>
<div style="display:grid;grid-template-columns:repeat(3,1fr);gap:10px">{posters}</div>
</div>{nav("home")}</div>"""


def together_screen():
    def viewing(name, title, status, frac, live=True, color="#ff7a3d"):
        return f"""<div class="card" style="padding:12px;border-radius:16px;margin-bottom:8px"><div class="row">{avatar(name)}
<div style="flex:1;min-width:0"><div style="font-size:14px;font-weight:700">{name}</div>
<div style="font-size:13px;color:#a7adbd">{title}</div>
<div class="progress"><b style="width:{frac}%;background:{color}"></b></div>
<div style="font-size:11px;font-weight:600;color:{'#ff7a3d' if live else '#6f7588'}">{status}</div></div></div></div>"""

    chips = "".join(
        f'<div style="display:flex;align-items:center;gap:6px;background:#10131b;border:1px solid #262b3a;border-radius:999px;padding:4px 10px 4px 4px">'
        f'{avatar(n, 24)}<span style="font-size:11px;font-weight:600">{n}</span><span style="font-size:10px;color:{c}">{s}</span></div>'
        for n, s, c in [("You", "host", "#ff7a3d"), ("Mei", "in sync", "#3ccf8e"), ("Daniel", "in sync", "#3ccf8e")]
    )
    return f"""<div class="phone">{STATUS}<div class="screen">
{topbar("Watch party · Activity", "Together", "2 friends are watching from your phone right now.")}
<div class="card" style="padding:0;overflow:hidden">
  <div class="poster t2" style="height:96px;border-radius:0;padding:14px"><span class="pill" style="background:#ff7a3d;color:#1a0e07;align-self:flex-start;margin-bottom:auto">IN A ROOM</span>
  <div style="font-size:19px;font-weight:800">The Salt Road</div></div>
  <div style="padding:12px 14px"><div style="display:flex;gap:6px;flex-wrap:wrap">{chips}</div>
  <div style="font-size:12px;color:#a7adbd;margin-top:10px">Playing · 0:41:12 · everyone within 60 ms</div></div>
</div>
<div class="section"><h3>Watching from your phone</h3></div>
{viewing("Tomás", "Nightfall Protocol", "Playing · 1:12:40 of 1:58:03 · 61%", 61)}
{viewing("Arjun", "Glass Orchard · S1 E3", "Paused · 18:22 of 44:10 · 41%", 41)}
<div class="section"><h3>Who watched what</h3><a>CLEAR</a></div>
{viewing("Mei", "Monsoon Letters", "Finished · 1:52:00 · yesterday", 100, live=False, color="#3ccf8e")}
</div>{nav("groups")}</div>"""


def qr_svg(text):
    q = segno.make(text, error="m")
    m = q.matrix
    n = len(m)
    cells = "".join(f'<rect x="{x}" y="{y}" width="1.02" height="1.02"/>' for y, row in enumerate(m) for x, v in enumerate(row) if v)
    return f'<svg viewBox="0 0 {n} {n}" style="width:100%;height:100%" shape-rendering="crispEdges"><g fill="#000">{cells}</g></svg>'


def friends_screen():
    link = f"cinemesh://join?c=482915&h=192.168.1.37&p={secrets.token_hex(32)}&n=Priya%27s+Fold"

    def peer(name, device, detail, online=True):
        badge = '<span class="pill" style="background:#3a2216;color:#ff7a3d">SHARING</span>' if online else '<span class="pill" style="background:#1c2030;color:#a7adbd">AWAY</span>'
        return f"""<div class="row" style="padding:10px 0;border-top:1px solid #262b3a">{avatar(name, 36, online)}
<div style="flex:1"><div style="font-size:14px;font-weight:700">{device}</div><div style="font-size:11px;color:#a7adbd">{detail}</div></div>
<div style="text-align:right">{badge}<div style="font-size:11px;color:#ff5d5d;font-weight:600;margin-top:6px">Remove</div></div></div>"""

    return f"""<div class="phone">{STATUS}<div class="screen">
{topbar("Group", "Friends", "4 of 5 phones here")}
<div class="card" style="text-align:center">
  <div style="font-size:17px;font-weight:700;text-align:left">Invite someone</div>
  <div style="font-size:12px;color:#a7adbd;text-align:left;margin:4px 0 12px">Anyone on this Wi-Fi can scan it. You approve each phone.</div>
  <div style="width:184px;height:184px;margin:0 auto;background:#fff;border-radius:14px;padding:12px">{qr_svg(link)}</div>
  <div style="font-size:11px;color:#a7adbd;margin:10px 0 6px">or type the code</div>
  <div style="font-size:30px;font-weight:800;color:#ff7a3d;letter-spacing:.04em">482 915</div>
  <div style="display:flex;justify-content:space-between;font-size:12px;color:#a7adbd;margin-top:8px;border-top:1px solid #262b3a;padding-top:8px"><span>Address</span><span style="color:#f4f5f8">192.168.1.37</span></div>
</div>
<div class="section"><h3>Who's here</h3></div>
{peer("Tomás", "Tomás's Pixel 8", "84% battery · serving 1 stream · 96 titles")}
{peer("Mei", "Mei's Tab S9", "61% battery · 41 titles shared")}
{peer("Daniel", "Daniel's OnePlus 12", "Last seen 2 hours ago", online=False)}
</div>{nav("devices")}</div>"""


def player_screen():
    scene = """<svg viewBox="0 0 844 390" preserveAspectRatio="xMidYMid slice" style="position:absolute;inset:0;width:100%;height:100%">
<rect width="844" height="390" fill="#24345e"/><rect y="120" width="844" height="80" fill="#3b3f73"/><rect y="180" width="844" height="60" fill="#7a4a6e"/>
<circle cx="600" cy="230" r="62" fill="#ff9f5f"/><rect y="236" width="844" height="154" fill="#16203d"/>
<path d="M0 260 L120 200 L230 250 L360 180 L480 255 L620 205 L760 250 L844 225 L844 390 L0 390Z" fill="#0f1730"/>
<path d="M0 320 L180 280 L340 330 L520 290 L700 335 L844 300 L844 390 L0 390Z" fill="#0a0f20"/></svg>"""
    chip = lambda n, s, c: (f'<div style="display:flex;align-items:center;gap:6px;background:rgba(7,8,13,.7);border-radius:999px;padding:3px 10px 3px 3px">'
                            f'{avatar(n, 22)}<span style="font-size:11px;font-weight:600">{n}</span><span style="font-size:10px;color:{c}">{s}</span></div>')
    glass = lambda k, size=40: f'<div style="width:{size}px;height:{size}px;border-radius:50%;background:rgba(255,255,255,.14);display:grid;place-items:center;color:#fff"><div style="width:{int(size*.55)}px;height:{int(size*.55)}px">{icon(I[k])}</div></div>'
    return f"""<div class="phone" style="width:844px;height:390px">{scene}
<div style="position:absolute;inset:0;background:rgba(0,0,0,.35)"></div>
<div style="position:absolute;left:0;right:0;top:0;padding:16px 22px;display:flex;align-items:center;gap:14px;background:rgba(0,0,0,.45)">
  {glass('close', 36)}<div style="flex:1"><div style="font-size:16px;font-weight:700">The Salt Road</div><div style="font-size:11px;color:#c9cdd8">Watching together · 3 in the room</div></div>
  <div style="display:flex;gap:6px">{chip('Mei','in sync','#3ccf8e')}{chip('Daniel','in sync','#3ccf8e')}</div>{glass('cc', 36)}{glass('speed', 36)}
</div>
<div style="position:absolute;left:0;right:0;bottom:0;padding:12px 22px 16px;background:rgba(0,0,0,.5)">
  <div style="display:flex;justify-content:space-between;font-size:12px;font-weight:600"><span>0:41:12</span><span style="color:#c9cdd8">-1:14:48</span></div>
  <div style="position:relative;height:4px;border-radius:3px;background:rgba(255,255,255,.25);margin:8px 0 12px">
    <div style="position:absolute;left:0;top:0;bottom:0;width:58%;background:rgba(255,255,255,.4);border-radius:3px"></div>
    <div style="position:absolute;left:0;top:0;bottom:0;width:35.5%;background:#ff7a3d;border-radius:3px"></div>
    <div style="position:absolute;left:35.5%;top:-6px;width:16px;height:16px;margin-left:-8px;border-radius:50%;background:#fff"></div></div>
  <div style="display:flex;align-items:center;justify-content:center;gap:26px;position:relative">
    <div style="position:absolute;left:0;display:flex;gap:8px">{glass('lock', 36)}</div>
    {glass('back10', 44)}<div style="width:60px;height:60px;border-radius:50%;background:#ff7a3d;display:grid;place-items:center;color:#1a0e07"><div style="width:30px;height:30px">{icon(I['pause'])}</div></div>{glass('fwd10', 44)}
  </div>
</div></div>"""


def shot(screen, eyebrow, headline, para, bullets, landscape=False):
    items = "".join(f"<li>{b}</li>" for b in bullets)
    extra = ".phone svg{width:100%;height:100%}.phone .gear svg,.phone .btn svg{width:16px;height:16px}.phone .nav svg{width:21px;height:21px}.phone .avatar svg{width:auto}"
    copy = f'<div class="copy"><div class="eyebrow">{eyebrow}</div><h1>{headline}</h1><p>{para}</p><ul>{items}</ul></div>'
    if landscape:
        body = f'<div class="frame" style="gap:64px;padding:0 72px">{copy.replace("max-width:470px", "")}<div>{screen}</div></div>'
        return page(body, 1440, 900, extra + ".copy{max-width:400px}.copy h1{font-size:46px}")
    return page(f'<div class="frame">{copy}<div style="transform:scale(.98)">{screen}</div></div>', 1440, 900, extra)


def write(name, html):
    (OUT / name).write_text(html, encoding="utf-8")


write("screenshot-home.html", shot(
    home_screen(), "Your group's library", "Every film on every phone, in one place",
    "Titles from all your friends' phones show up in one library, with the phone each one lives on. Tap and it streams straight from that phone.",
    ["Episodes fold into one card per show", "Continue where you stopped, on any title", "See who's online before you pick"]))
write("screenshot-together.html", shot(
    together_screen(), "Watch together · Activity", "Same second on every phone",
    "Start a room and everyone's player follows the same timeline. If you own the files, you also see who is watching what, and how far they got.",
    ["Anyone in the room can play, pause or seek", "Live progress for friends streaming from you", "A history of who watched what"]))
write("screenshot-friends.html", shot(
    friends_screen(), "Joining", "One scan to join",
    "The host shows a QR code. A friend scans it in the app or with their camera, compares six digits, and the host taps approve.",
    ["The QR carries the host's certificate pin", "Six digits still work without a camera", "Remove a phone and every phone forgets it"]))
write("screenshot-player.html", shot(
    player_screen(), "The player", "Made for a phone held sideways",
    "Brightness and volume on the edges, double-tap to skip, track and speed menus, and a lock for when the phone is passed around.",
    ["FFmpeg audio for AC3, DTS and TrueHD", "Falls back to software decoding on older phones", "Hand any title to VLC in one tap"], landscape=True))

# ---------------------------------------------------------------- banner and social preview

def poster(c, k, t, w, h, rot):
    return (f'<div class="poster {c}" style="width:{w}px;height:{h}px;transform:rotate({rot}deg);border-radius:16px;'
            f'box-shadow:0 18px 40px rgba(0,0,0,.45)"><div class="k">{k}</div><div class="t" style="font-size:17px">{t}</div></div>')


banner = f"""<div style="width:1600px;height:400px;background:#07080d;display:flex;align-items:center;padding:0 110px;gap:40px;position:relative;overflow:hidden">
<div style="flex:1">
  <div style="display:flex;align-items:center;gap:22px"><div class="mark" style="width:86px;height:86px">{MARK}</div>
  <div style="font-size:84px;font-weight:800;letter-spacing:-.04em">CineMesh</div></div>
  <div style="font-size:29px;line-height:1.35;color:#a7adbd;margin-top:22px;max-width:700px">Stream your friends' films phone to phone over Wi-Fi, alone or in sync. No internet, no account.</div>
</div>
<div style="position:relative;width:560px;height:400px">
  <div style="position:absolute;left:40px;top:70px">{poster('t5', 'Series · 10 episodes', 'Harbour Lights', 170, 250, -8)}</div>
  <div style="position:absolute;left:200px;top:40px">{poster('t2', '2021 · 1h 48m', 'The Salt Road', 170, 250, 0)}</div>
  <div style="position:absolute;left:360px;top:70px">{poster('t7', '2018 · 2h 01m', 'Monsoon Letters', 170, 250, 8)}</div>
  <div style="position:absolute;left:150px;top:318px;background:#181c28;border:1px solid #262b3a;border-radius:999px;padding:10px 18px;display:flex;gap:10px;align-items:center;font-size:16px;font-weight:600">
    <span style="width:10px;height:10px;border-radius:50%;background:#3ccf8e"></span>3 phones watching together</div>
</div></div>"""
write("banner.html", page(banner, 1600, 400, ".mark svg{width:100%;height:100%}"))

social = f"""<div style="width:1280px;height:640px;background:#07080d;display:flex;align-items:center;padding:0 90px;gap:30px;overflow:hidden">
<div style="flex:1">
  <div style="display:flex;align-items:center;gap:20px"><div class="mark" style="width:92px;height:92px">{MARK}</div>
  <div style="font-size:82px;font-weight:800;letter-spacing:-.04em">CineMesh</div></div>
  <div style="font-size:34px;line-height:1.32;color:#f4f5f8;margin-top:30px;font-weight:600;max-width:600px">Watch your friends' films without copying them.</div>
  <div style="font-size:24px;line-height:1.45;color:#a7adbd;margin-top:16px;max-width:600px">Phone-to-phone streaming and synced watch parties for Android, over your own Wi-Fi.</div>
</div>
<div style="position:relative;width:460px;height:640px">
  <div style="position:absolute;left:20px;top:120px">{poster('t5', 'Series · 10 episodes', 'Harbour Lights', 200, 296, -7)}</div>
  <div style="position:absolute;left:220px;top:170px">{poster('t2', '2021 · 1h 48m', 'The Salt Road', 200, 296, 6)}</div>
</div></div>"""
write("social-preview.html", page(social, 1280, 640, ".mark svg{width:100%;height:100%}"))

logo = MARK.replace('viewBox="18 18 72 72"', 'viewBox="0 0 108 108" width="512" height="512"').replace(
    "<path", '<rect width="108" height="108" rx="28" fill="#FF7A3D"/><path', 1)
(OUT.parent / "logo.svg").write_text(logo, encoding="utf-8")
print("written")
