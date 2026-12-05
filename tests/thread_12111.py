"""Check cost hook thread ownership on a disposable Minecraft 1.21.11 server."""

import re
import time

from lifecycle_12111 import connect, expect


EXPECTED = {"SCOPE", "ENTITY", "BLOCK_ENTITY", "SCHEDULED", "SCHEDULED_CALLBACK", "INDEX", "RANDOM"}


def check(rcon):
    expect(rcon, "cg create thread_qa", "created group", 0)
    expect(rcon, "cg addat thread_qa 42 30", "added chunk", 0)
    expect(rcon, "cg cost real on", "真实成本 -> 开", 0)
    expect(rcon, "cg always thread_qa", "is now always-loaded")
    expect(rcon, "cg probe 42 30", "run=true")
    expect(rcon, "cg randomtick mode off", "-> off", 0)
    expect(rcon, "cg speed thread_qa 200", "200%", 0)
    expect(rcon, "setblock 675 80 481 minecraft:furnace", "Changed the block", 0)
    expect(rcon, "summon minecraft:item 675 81 481 {Item:{id:\"minecraft:coal\",count:1}}", "Summoned", 0)

    # Trigger several fluid callbacks across sampling and non-sampling ticks.
    for x in (677, 680, 683):
        expect(rcon, f"setblock {x} 79 488 minecraft:stone", "Changed the block", 0)
        expect(rcon, f"setblock {x} 80 488 minecraft:water", "Changed the block", 0)
        time.sleep(0.4)

    output = expect(rcon, "cg diag", "workerSkipped=[]")
    match = re.search(r"tickThread=\[([^\]]*)\]", output)
    owner = set(match.group(1).split(",")) if match else set()
    assert owner == EXPECTED, f"Missing hooks: {EXPECTED - owner}; {output}"
    print("PASS " + match.group(0) + " workerSkipped=[]")


if __name__ == "__main__":
    connection = connect()
    try:
        check(connection)
    finally:
        connection.close()
