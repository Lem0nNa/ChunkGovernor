"""F13 regrouping, durable deferred settlement, and scheduled-state recovery checks."""

import argparse
import json
from pathlib import Path
import time

from lifecycle_12111 import connect, expect


def read(store):
    return json.loads(store.read_bytes())


def group(store, name):
    return next(item for item in read(store)["groups"] if item["name"] == name)


def before(rcon, store):
    expect(rcon, "cg create qa_undo", "created group", 0)
    expect(rcon, "cg later qa_undo 600 ALWAYS", "scheduled ALWAYS", 0)
    original = group(store, "qa_undo")
    expect(rcon, "cg pause qa_undo", "paused", 0)
    expect(rcon, "cg undo", "已撤销", 0)
    restored = group(store, "qa_undo")
    assert restored["state"] == "NORMAL", restored
    assert restored["dueTick"] == original["dueTick"] and restored["dueState"] == "ALWAYS", restored

    expect(rcon, "cg create qa_mixed", "created group", 0)
    expect(rcon, "cg addat qa_mixed 700 700", "added chunk", 0)
    expect(rcon, "cg addat qa_mixed 720 720", "added chunk", 0)
    expect(rcon, "forceload add 11200 11200", "Marked chunk", 0)
    expect(rcon, "execute if loaded 11200 80 11200 run time query gametime", "The time is")
    expect(rcon, "cg probe 720 720", "status=UNLOADED", 0)
    expect(rcon, "cg speed qa_mixed 0", "0%", 0)
    expect(rcon, "cg probe 700 700", "gate=true")
    time.sleep(0.5)
    expect(rcon, "cg speed qa_mixed 100", "100%", 0)
    expect(rcon, "cg probe 700 700", "gate=false")
    assert len(read(store)["deferredScheduledShifts"]) == 1
    assert "重读失败" not in rcon.cmd("cg reload")
    expect(rcon, "cg radius qa_undo 9", "激活半径 = 9", 0)
    assert group(store, "qa_undo")["radius"] == 9
    expect(rcon, "cg clear qa_mixed", "cleared 2", 0)
    assert group(store, "qa_mixed")["chunks"] == []
    assert len(read(store)["deferredScheduledShifts"]) == 1
    print("PASS mixed-loaded thaw, reload, truthful clear, and exact appointment undo")

    expect(rcon, "cg create qa_retry", "created group", 0)
    expect(rcon, "cg later qa_retry 3 ALWAYS", "scheduled ALWAYS", 0)
    blocker = store.with_name(store.name + ".tmp")
    blocker.mkdir()
    try:
        expect(rcon, "cg status qa_retry", "常加载")
        assert group(store, "qa_retry")["dueState"] == "ALWAYS"
        expect(rcon, "cg reload", "重读失败", 0)
    finally:
        blocker.rmdir()
    deadline = time.monotonic() + 15
    while group(store, "qa_retry")["dueTick"] != -1:
        assert time.monotonic() < deadline, "scheduled persistence never recovered"
        time.sleep(0.25)
    assert group(store, "qa_retry")["state"] == "ALWAYS"
    print("PASS failed scheduled write recovered, and reload did not re-arm the appointment")


    check_merge_transaction(rcon, store)


def check_merge_transaction(rcon, store):
    expect(rcon, "cg create qa_left", "created group", 0)
    expect(rcon, "cg create qa_right", "created group", 0)
    expect(rcon, "cg addat qa_left 850 850", "added chunk", 0)
    expect(rcon, "cg addat qa_right 860 860", "added chunk", 0)
    original = group(store, "qa_left")
    blocker = store.with_name(store.name + ".tmp")
    blocker.mkdir()
    try:
        expect(rcon, "cg merge qa_left qa_right", "合并未确认保存", 0)
        expect(rcon, "cg status qa_left", "区块=1", 0)
        expect(rcon, "cg status qa_right", "区块=1", 0)
        assert group(store, "qa_left") == original
        assert group(store, "qa_right")["chunks"] == [[860, 860]]
    finally:
        blocker.rmdir()
    expect(rcon, "cg merge qa_left qa_right", "merged 1", 0)
    assert all(item["name"] != "qa_left" for item in read(store)["groups"])
    assert group(store, "qa_right")["chunks"] == [[860, 860], [850, 850]]
    blocker.mkdir()
    try:
        expect(rcon, "cg undo", "撤销未确认保存", 0)
        expect(rcon, "cg undo list", "merge qa_left -> qa_right", 0)
        expect(rcon, "cg status qa_right", "区块=2", 0)
    finally:
        blocker.rmdir()
    expect(rcon, "cg undo", "已撤销", 0)
    assert group(store, "qa_left") == original
    assert group(store, "qa_right")["chunks"] == [[860, 860]]
    print("PASS merge and undo preserve both sides on failed writes and can be retried")


def after(rcon, store):
    assert group(store, "qa_retry")["dueTick"] == -1
    assert len(read(store)["deferredScheduledShifts"]) == 1
    expect(rcon, "forceload add 11520 11520", "Marked chunk", 0)
    expect(rcon, "execute if loaded 11520 80 11520 run time query gametime", "The time is")
    expect(rcon, "cg probe 720 720", "gate=false")
    expect(rcon, "cg radius qa_undo 10", "激活半径 = 10", 0)
    assert not read(store).get("deferredScheduledShifts")
    print("PASS deferred shift survived clean stop, settled on load and was removed from disk")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=("before", "after"))
    parser.add_argument("--world", required=True, type=Path, help="fresh disposable world")
    args = parser.parse_args()
    store = args.world.resolve() / "chunkgroups.json"
    connection = connect()
    try:
        (before if args.phase == "before" else after)(connection, store)
    finally:
        connection.close()
