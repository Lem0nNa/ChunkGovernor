"""Exercise reload rejection and a queued fluid tick across a real server restart."""

import argparse
import json
import re
from pathlib import Path
import time


def connect():
    helper = Path(__file__).with_name("cgtest.py").read_text(encoding="utf-8")
    namespace = {}
    exec(compile(helper.split("# ---------------------------------------------------------------- setup")[0],
                 "cgtest_head", "exec"), namespace)
    namespace["r"].close()
    return namespace["Rcon"]()


def expect(rcon, command, expected, timeout=8):
    deadline = time.monotonic() + timeout
    while True:
        response = rcon.cmd(command)
        if expected in response:
            return response
        if time.monotonic() >= deadline:
            raise AssertionError(f"{command}: expected {expected!r}, got {response!r}")
        time.sleep(0.15)


def before(rcon, store):
    expect(rcon, "cg create lifecycle_qa", "created group", 0)
    expect(rcon, "cg addat lifecycle_qa 42 30", "added chunk", 0)
    rcon.cmd("cg always lifecycle_qa")
    expect(rcon, "cg probe 42 30", "run=true")
    original = store.read_bytes()
    assert any(group["name"] == "lifecycle_qa" and [42, 30] in group["chunks"]
               for group in json.loads(original)["groups"]), "RCON and --world point at different worlds"
    try:
        for rejected in (b'{"version":999,"groups":[]}', b'{"version":2,"teams":[{}]}'):
            store.write_bytes(rejected)
            expect(rcon, "cg reload", "重读失败", 0)
            expect(rcon, "cg probe 42 30", "run=true", 0)
            expect(rcon, "cg status lifecycle_qa", "区块=1", 0)
            time.sleep(11)  # Cross the periodic group save with an unpaused 20 TPS server.
            assert store.read_bytes() == rejected, "rejected file was overwritten"
    finally:
        store.write_bytes(original)
        rcon.cmd("cg reload")
    rcon.cmd("cg speed lifecycle_qa 0")
    expect(rcon, "cg probe 42 30", "gate=true")
    rcon.cmd("setblock 680 79 488 minecraft:air")
    expect(rcon, "setblock 680 80 488 minecraft:water", "Changed the block", 0)
    expect(rcon, "execute if block 680 79 488 air run time query gametime", "The time is")
    print("PASS reload protection; stop the server normally and restart the same world")


def after(rcon, store):
    expect(rcon, "cg status lifecycle_qa", "速度=0%")
    expect(rcon, "cg probe 42 30", "gate=true")
    expect(rcon, "execute if block 680 79 488 air run time query gametime", "The time is")
    def world_time():
        return int(re.search(r"\d+", rcon.cmd("time query gametime")).group())

    expect(rcon, "tick freeze", "frozen", 0)
    try:
        rcon.cmd("cg speed lifecycle_qa 100")
        start = world_time()
        for step in range(1, 6):
            rcon.cmd("tick step 1")
            deadline = time.monotonic() + 5
            while world_time() < start + step:
                assert time.monotonic() < deadline, "world step timed out"
                time.sleep(0.03)
            assert world_time() == start + step
            expected = "air" if step < 5 else "water"
            expect(rcon, f"execute if block 680 79 488 {expected} run time query gametime",
                   "The time is", 0)
    finally:
        rcon.cmd("tick unfreeze")
    print("PASS frozen fluid tick retained its exact five-tick delay across restart")


    expect(rcon, "cg later lifecycle_qa 1 NORMAL", "scheduled NORMAL", 0)
    expect(rcon, "cg status lifecycle_qa", "原版")
    group = next(g for g in json.loads(store.read_bytes())["groups"] if g["name"] == "lifecycle_qa")
    assert group["dueTick"] == -1 and group.get("dueState") is None, group
    print("PASS scheduled transition applied and cleared on disk")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=("before", "after"))
    parser.add_argument("--world", required=True, type=Path, help="explicit disposable server world")
    args = parser.parse_args()
    store = args.world.resolve() / "chunkgroups.json"
    if not (store.parent / "level.dat").is_file():
        parser.error("the disposable world must already be running")
    connection = connect()
    try:
        before(connection, store) if args.phase == "before" else after(connection, store)
    finally:
        connection.close()


if __name__ == "__main__":
    main()
