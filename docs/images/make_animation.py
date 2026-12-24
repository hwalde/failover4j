#!/usr/bin/env python3
"""Draws the animation of the README: four calls, four reasons, four reactions.

Run it without arguments. It writes failover-<language>-<theme>.svg next to itself. GitHub plays animated SVGs in
images as long as they need no script, so everything is CSS. Without motion (prefers-reduced-motion) the first scene
stands still.
"""
from pathlib import Path

SCENE = 5.0          # seconds
W, H = 960, 400
APP = (40, 150, 230, 100)
ROUTES = {"deepseek": 60, "claude": 170, "gpt": 280}
RX, RW, RH = 660, 260, 72
START, END = (270, 200), 660

THEMES = {
    "light": dict(bg="#ffffff", line="#d0d7de", card="#f6f8fa", text="#1f2328", dim="#59636e", red="#cf222e",
                  green="#1a7f37", yellow="#9a6700", blue="#0969da", redbg="#ffebe9", greenbg="#dafbe1", yellowbg="#fff8c5"),
    "dark": dict(bg="#0d1117", line="#30363d", card="#161b22", text="#e6edf3", dim="#9198a1", red="#f85149",
                 green="#3fb950", yellow="#d29922", blue="#4493f8", redbg="#3c1618", greenbg="#12331c", yellowbg="#362a0c"),
}

TEXTS = {
    "en": dict(app="your app", alt="Four failed LLM calls and how Failover4J reacts",
               s=[("503", "The provider is down.", "Ask again, then switch."),
                  ("429", "Your credit is gone.", "Switch at once and tell a human."),
                  ("200", "Fine for the provider, useless for you.", "Tell the next model what was wrong."),
                  ("400", "Your own request is wrong.", "Stop. Nobody else could answer it either.")],
               again="again", down="503 overloaded", credit="429 no credits", two="200, but 2 ideas instead of 3",
               three="3 ideas", hint="\u201cexpected 3, got 2\u201d", bad="400 unknown parameter", ok="200 OK", mail="mail to you"),
    "de": dict(app="deine App", alt="Vier gescheiterte LLM-Aufrufe und wie Failover4J reagiert",
               s=[("503", "Der Anbieter ist gestört.", "Noch einmal fragen, dann wechseln."),
                  ("429", "Dein Guthaben ist leer.", "Sofort wechseln und Bescheid geben."),
                  ("200", "Für den Anbieter alles gut, für dich nutzlos.", "Dem nächsten Modell sagen, was falsch war."),
                  ("400", "Deine eigene Anfrage ist falsch.", "Aufhören. Die kann auch sonst niemand beantworten.")],
               again="noch mal", down="503 überlastet", credit="429 kein Guthaben", two="200, aber 2 statt 3 Ideen",
               three="3 Ideen", hint="„erwartet 3, erhalten 2“", bad="400 falscher Parameter", ok="200 OK", mail="Mail an dich"),
    "zh": dict(app="你的应用", alt="四次失败的 LLM 调用，以及 Failover4J 的应对",
               s=[("503", "服务商宕机了。", "再试一次，然后切换。"),
                  ("429", "你的余额用完了。", "立即切换，并通知负责人。"),
                  ("200", "服务商说成功，但答案没法用。", "告诉下一个模型哪里不对。"),
                  ("400", "是你自己的请求写错了。", "停下。换谁都答不了。")],
               again="重试", down="503 过载", credit="429 余额不足", two="200，但只有 2 个点子",
               three="3 个点子", hint="“要 3 个，只有 2 个”", bad="400 未知参数", ok="200 OK", mail="发邮件给你"),
}


class Film:
    def __init__(self, total):
        self.total, self.css, self.body, self.n = total, [], [], 0

    def pct(self, t):
        return f"{100 * t / self.total:.2f}%"

    def show(self, svg, spans, still=False):
        """Visible during the given spans [(from, to)]. still: also visible if nothing moves."""
        self.n += 1
        frames, fade = ["0%{opacity:0}"], 0.18
        for a, b in spans:
            frames.append(f"{self.pct(max(a, 0.01))}{{opacity:0}}{self.pct(a + fade)}{{opacity:1}}"
                          f"{self.pct(b - fade)}{{opacity:1}}{self.pct(b)}{{opacity:0}}")
        frames.append("100%{opacity:0}")
        self.css.append(f"@keyframes s{self.n}{{{''.join(frames)}}}#e{self.n}{{animation:s{self.n} {self.total}s linear infinite}}")
        self.body.append(f'<g id="e{self.n}" opacity="{1 if still else 0}">{svg}</g>')

    def fly(self, color, a, b, start, end):
        """A dot from one point to another."""
        self.n += 1
        (x1, y1), (x2, y2) = start, end
        move = lambda x, y: f"transform:translate({x}px,{y}px)"
        self.css.append(
            f"@keyframes s{self.n}{{0%{{opacity:0;{move(x1, y1)}}}{self.pct(max(a - .01, 0.005))}{{opacity:0;{move(x1, y1)}}}"
            f"{self.pct(a + .05)}{{opacity:1;{move(x1, y1)};animation-timing-function:cubic-bezier(.45,0,.4,1)}}"
            f"{self.pct(b)}{{opacity:1;{move(x2, y2)}}}{self.pct(b + .08)}{{opacity:0;{move(x2, y2)}}}100%{{opacity:0;{move(x2, y2)}}}}}"
            f"#e{self.n}{{animation:s{self.n} {self.total}s linear infinite}}")
        self.body.append(f'<circle id="e{self.n}" r="8" fill="{color}" opacity="0"/>')


def esc(text):
    return text.replace("&", "&amp;").replace("<", "&lt;")


def draw(lang, theme):
    c, t = THEMES[theme], TEXTS[lang]
    film = Film(SCENE * len(t["s"]))
    port = lambda route: (END, ROUTES[route] + RH / 2)

    def text(x, y, s, size=16, color=c["text"], weight=400, anchor="start", mono=False):
        family = "ui-monospace,SFMono-Regular,Menlo,Consolas,monospace" if mono else \
            "-apple-system,BlinkMacSystemFont,'Segoe UI','Noto Sans','PingFang SC','Microsoft YaHei',Helvetica,Arial,sans-serif"
        return (f'<text x="{x}" y="{y}" font-family="{family}" font-size="{size}" font-weight="{weight}" fill="{color}" '
                f'text-anchor="{anchor}">{esc(s)}</text>')

    def result(route, label, color, fill, spans, still=False):
        y = ROUTES[route]
        film.show(f'<rect x="{RX}" y="{y}" width="{RW}" height="{RH}" rx="10" fill="{fill}" stroke="{color}" stroke-width="2"/>'
                  + text(RX + 20, y + 30, route, 17, c["text"], 600, mono=True)
                  + text(RX + 20, y + 54, label, 15, color, 600), spans, still)

    def reply(label, color, fill, spans, still=False):
        film.show(f'<rect x="{APP[0]}" y="{APP[1]}" width="{APP[2]}" height="{APP[3]}" rx="10" fill="{fill}" stroke="{color}" stroke-width="2"/>'
                  + text(APP[0] + 20, APP[1] + 38, t["app"], 18, c["text"], 600) + text(APP[0] + 20, APP[1] + 70, label, 16, color, 600),
                  spans, still)

    static = [f'<rect width="{W}" height="{H}" rx="12" fill="{c["bg"]}"/>']
    for route, y in ROUTES.items():
        mid = (START[0] + END) / 2
        static.append(f'<path d="M{START[0]} {START[1]} L{END} {y + RH / 2}" stroke="{c["line"]}" stroke-width="2" '
                      f'stroke-dasharray="3 6" fill="none"/>')
        static.append(f'<rect x="{RX}" y="{y}" width="{RW}" height="{RH}" rx="10" fill="{c["card"]}" stroke="{c["line"]}"/>'
                      + text(RX + 20, y + 43, route, 17, c["dim"], 600, mono=True))
    static.append(f'<rect x="{APP[0]}" y="{APP[1]}" width="{APP[2]}" height="{APP[3]}" rx="10" fill="{c["card"]}" stroke="{c["line"]}"/>'
                  + text(APP[0] + 20, APP[1] + 38, t["app"], 18, c["text"], 600)
                  + text(APP[0] + 20, APP[1] + 70, "llm.call(…)", 16, c["blue"], 400, mono=True))

    colors = [c["yellow"], c["red"], c["yellow"], c["red"]]
    for i, (code, what, reaction) in enumerate(t["s"]):
        a, b = i * SCENE + .05, (i + 1) * SCENE - .05
        film.show(text(40, 50, code, 34, colors[i], 700, mono=True) + text(112, 40, what, 18, c["text"], 600)
                  + text(112, 64, reaction, 17, c["dim"]), [(a, b)], i == 0)
        dots = "".join(f'<circle cx="{40 + 18 * k}" cy="372" r="4" fill="{c["blue"] if k == i else c["line"]}"/>' for k in range(4))
        film.show(dots, [(a - .05, b + .05)], i == 0)

    ds, cl = port("deepseek"), port("claude")

    # 1: down. Ask again, then switch.
    film.fly(c["blue"], .3, .8, START, ds)
    result("deepseek", t["down"], c["red"], c["redbg"], [(.8, 1.55), (2.05, 4.9)], True)
    film.show(text(475, 120, t["again"], 14, c["dim"], 400, "middle"), [(1.5, 2.2)])
    film.fly(c["blue"], 1.55, 2.05, START, ds)
    film.fly(c["blue"], 2.55, 3.05, START, cl)
    result("claude", t["ok"], c["green"], c["greenbg"], [(3.05, 4.9)], True)
    film.fly(c["green"], 3.15, 3.65, cl, START)
    reply("✓ " + t["ok"], c["green"], c["greenbg"], [(3.65, 4.9)], True)

    # 2: no credits. Switch and tell a human.
    o = SCENE
    film.fly(c["blue"], o + .3, o + .8, START, ds)
    result("deepseek", t["credit"], c["red"], c["redbg"], [(o + .8, o + 4.9)])
    film.fly(c["blue"], o + 1.3, o + 1.8, START, cl)
    result("claude", t["ok"], c["green"], c["greenbg"], [(o + 1.8, o + 4.9)])
    film.fly(c["green"], o + 1.9, o + 2.4, cl, START)
    reply("✓ " + t["ok"], c["green"], c["greenbg"], [(o + 2.4, o + 4.9)])
    mail = (f'<g transform="translate(40,290)"><rect width="30" height="21" rx="3" fill="{c["yellowbg"]}" stroke="{c["yellow"]}" stroke-width="2"/>'
            f'<path d="M2 3 L15 13 L28 3" fill="none" stroke="{c["yellow"]}" stroke-width="2"/></g>' + text(82, 306, t["mail"], 16, c["yellow"], 600))
    film.show(mail, [(o + 1.2, o + 4.9)])

    # 3: unusable. The next model hears what was wrong.
    o = 2 * SCENE
    film.fly(c["blue"], o + .3, o + .8, START, ds)
    result("deepseek", t["two"], c["yellow"], c["yellowbg"], [(o + .8, o + 4.9)])
    film.fly(c["yellow"], o + .95, o + 1.45, ds, START)
    film.fly(c["yellow"], o + 1.9, o + 2.5, START, cl)
    film.show(text(465, 232, t["hint"], 15, c["yellow"], 600, "middle"), [(o + 1.7, o + 4.0)])
    result("claude", "✓ " + t["three"], c["green"], c["greenbg"], [(o + 2.6, o + 4.9)])
    film.fly(c["green"], o + 2.75, o + 3.25, cl, START)
    reply("✓ " + t["three"], c["green"], c["greenbg"], [(o + 3.25, o + 4.9)])

    # 4: our own mistake. Stop.
    o = 3 * SCENE
    film.fly(c["blue"], o + .3, o + .8, START, ds)
    film.show(f'<rect x="{RX}" y="{ROUTES["deepseek"]}" width="{RW}" height="{RH}" rx="10" fill="{c["card"]}" stroke="{c["text"]}" stroke-width="2"/>'
              + text(RX + 20, ROUTES["deepseek"] + 30, "deepseek", 17, c["text"], 600, mono=True)
              + text(RX + 20, ROUTES["deepseek"] + 54, t["bad"], 15, c["dim"], 600), [(o + .8, o + 4.9)])
    film.fly(c["red"], o + .95, o + 1.45, ds, START)
    reply("✗ 400", c["red"], c["redbg"], [(o + 1.45, o + 4.9)])

    css = "".join(film.css)
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}" width="{W}" height="{H}" role="img" aria-label="{t["alt"]}">'
            f'<title>{t["alt"]}</title><style>@media (prefers-reduced-motion:no-preference){{{css}}}</style>'
            + "".join(static) + "".join(film.body) + "</svg>\n")


if __name__ == "__main__":
    here = Path(__file__).parent
    for lang in TEXTS:
        for theme in THEMES:
            path = here / f"failover-{lang}-{theme}.svg"
            path.write_text(draw(lang, theme), encoding="utf-8")
            print(path.name, path.stat().st_size, "bytes")
