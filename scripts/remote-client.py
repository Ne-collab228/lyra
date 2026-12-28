#!/usr/bin/env python3
"""Проверочный клиент протокола docs/remote-protocol.md: выполняет каждую команду и печатает обмен.

Использование: remote-client.py <папка данных Lyra>. Код выхода 0 — все ответы такие, как ожидались.
Только для демонстрационной Lyra: команды меняют очередь, оценки и настройки волны.
"""
import base64, json, socket, sys, time
from pathlib import Path

failures = []


class Client:
    def __init__(self, folder):
        port, token, _pid = (Path(folder) / "remote.port").read_text().split()
        self.sock = socket.create_connection(("127.0.0.1", int(port)), timeout=10)
        self.file = self.sock.makefile("rb")
        self.number = 0
        self.events = {}
        self.send({"hello": 1, "token": token, "client": "remote-client.py"})

    def send(self, obj):
        self.sock.sendall((json.dumps(obj, ensure_ascii=False) + "\n").encode())

    def read(self):
        line = self.file.readline()
        if not line:
            raise SystemExit("Lyra закрыла соединение")
        obj = json.loads(line)
        if "event" in obj:
            self.events[obj["event"]] = obj
        return obj

    def call(self, do, expect=True, **fields):
        self.number += 1
        request = {"id": self.number, "do": do, **fields}
        self.send(request)
        while True:
            reply = self.read()
            if reply.get("id") == self.number:
                break
        good = reply["ok"] if expect is True else reply.get("error") == expect
        print(("  " if good else "!!"), json.dumps(request, ensure_ascii=False), "->", short(reply))
        if not good:
            failures.append(do)
        return reply

    def state(self, what, check):
        end = time.time() + 8
        while time.time() < end:
            current = self.events.get("state")
            if current and check(current):
                print("    state:", short(current))
                return current
            self.read()
        failures.append(what)
        print("!! не дождался:", what, short(self.events.get("state", {})))
        return self.events.get("state")


def short(obj, limit=220):
    def cut(v):
        if isinstance(v, str):
            return v if len(v) <= 40 else v[:30] + "…(%d)" % len(v)
        if isinstance(v, list):
            return [cut(x) for x in v[:2]] + (["…всего %d" % len(v)] if len(v) > 2 else [])
        if isinstance(v, dict):
            return {k: cut(x) for k, x in v.items()}
        return v
    text = json.dumps(cut(obj), ensure_ascii=False)
    return text if len(text) <= limit else text[:limit] + "…"


def track_id(state):
    return (state.get("track") or {}).get("id")


def main():
    c = Client(sys.argv[1])
    hello = c.read()
    print("hello:", hello)
    c.state("первое состояние", lambda s: True)
    while "queue" not in c.events:
        c.read()
    c.state("поля состояния и очереди", lambda s: set(s["wave"]) == {"activity", "mood", "character", "language"}
            and s["canShuffle"] and "total" in c.events["queue"])

    found = c.call("search", query="Glass", filter="SONGS")
    ids = [i["ref"] for i in found["items"]]
    c.call("playFrom", list=found["list"], index=0)
    c.state("играет первый", lambda s: track_id(s) == ids[0] and s["playing"] and not s["buffering"])
    start = c.state("есть позиция", lambda s: True)["positionMs"]
    time.sleep(6)
    c.call("pause")
    paused = c.state("пауза", lambda s: not s["playing"])
    if paused["positionMs"] <= start + 3000:
        print("!! позиция не идёт (нет звукового устройства?)", start, paused["positionMs"])
        failures.append("position")
    c.call("play")
    c.state("игра", lambda s: s["playing"])
    c.call("toggle")
    c.state("пауза", lambda s: not s["playing"])
    c.call("toggle")
    c.call("next")
    c.state("следующий", lambda s: track_id(s) == ids[1])
    c.call("previous")
    c.state("предыдущий", lambda s: track_id(s) == ids[0])
    c.call("seek", positionMs=90000)
    c.state("перемотка", lambda s: s["positionMs"] >= 90000)
    c.call("volume", value=0.4)
    c.state("громкость", lambda s: s["volume"] == 0.4)
    c.call("mute", value=True)
    c.state("без звука", lambda s: s["muted"])
    c.call("mute", value=False)
    c.state("звук вернулся", lambda s: not s["muted"] and s["volume"] == 0.4)
    c.call("repeat", value="ALL")
    c.call("shuffle", value=True)
    c.state("повтор и перемешивание", lambda s: s["repeat"] == "ALL" and s["shuffle"])
    c.call("shuffle", value=False)
    c.call("like", value="LIKE")
    c.state("лайк", lambda s: s["track"]["like"] == "LIKE")
    c.call("like", value="NONE", track=ids[0])
    c.call("queue.skip", index=2, track=ids[2])
    c.state("прыжок", lambda s: track_id(s) == ids[2])
    c.call("queue.move", **{"from": 3, "to": 4, "track": ids[3]})
    c.state("трек на новом месте", lambda s: c.events["queue"]["items"][4 - c.events["queue"]["offset"]]["id"] == ids[3])
    c.call("queue.remove", index=0, track=ids[0])
    c.call("queue.next", track=ids[0])
    c.call("queue.add", track=ids[0])
    c.call("queue.remove", expect="not_found", index=0, track=ids[0])
    lyrics = c.call("lyrics")
    print("    строк текста:", len(lyrics.get("synced", [])))
    state = c.state("обложка", lambda s: s.get("track"))
    png = c.call("cover", key=state["track"]["cover"], size=256)
    assert base64.b64decode(png["png"]).startswith(b"\x89PNG")
    library = c.call("library")
    for item in library["items"][:2]:
        opened = c.call("open", kind=item["kind"], ref=item["ref"])
        c.call("playFrom", list=opened["list"], index=1)
        c.state("из библиотеки", lambda s: s["source"]["kind"] == item["kind"] and s["playing"])
    for kind in ("ALBUMS", "ARTISTS", "PLAYLISTS", "ALL", "VIDEOS"):
        result = c.call("search", query="a", filter=kind)
        item = next((i for i in result["items"] if i["kind"] != "TRACK"), None)
        if item:
            c.call("open", kind=item["kind"], ref=item["ref"])
    c.call("wave")
    c.state("волна", lambda s: s["source"]["kind"] == "WAVE" and s["playing"] and not s["canShuffle"])
    c.call("shuffle", expect="failed", value=True)
    c.call("wave", activity="ROAD", character="DISCOVER")
    c.state("настройки волны", lambda s: s["wave"]["activity"] == "ROAD" and s["wave"]["character"] == "DISCOVER")
    c.call("wave", activity=None, character="DEFAULT")
    c.state("настройки сброшены", lambda s: s["wave"]["activity"] is None and s["wave"]["character"] == "DEFAULT")
    c.call("wave", track=ids[0])
    c.state("волна от трека", lambda s: s["source"]["kind"] == "WAVE" and s["playing"])
    c.call("like", value="DISLIKE")
    c.call("show")
    c.call("dance", expect="unknown")
    c.call("volume", expect="bad_request")
    c.call("volume", value=1.0)
    c.call("pause")
    print("\nОшибок:", len(failures), failures if failures else "")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
