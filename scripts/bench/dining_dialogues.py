"""Multi-turn evidence check using authored scenarios and a disposable live-model stack."""
import asyncio
from collections import Counter
import json
from pathlib import Path
import re

from common import accounts, api, client, emit, save
from dining_holdout import load_cases, wait_for_index


def grade(turn, result, owner):
    answer = result["answer"]
    references = result["references"]
    scoped = all(owner.get(ref["documentId"]) == turn["shopId"] for ref in references)
    expected_label = turn.get("expectedLabel")
    evidence = not expected_label or any(ref["text"].startswith(expected_label + "。") for ref in references)
    matched = all(re.search(pattern, answer) for pattern in turn["required"])
    contradicted = any(re.search(pattern, answer) for pattern in turn.get("forbidden", ()))
    if turn["expect"] == "clarify":
        matched = matched and bool(re.search(r"[？?]|请.{0,6}(?:确认|告诉|说明|提供|问)|需要知道", answer))
    unexpected = bool(result.get("pendingReservations", []))
    return {**turn, "answer": answer, "references": references, "scoped": scoped,
            "evidence": evidence, "unexpected_reservation": unexpected,
            "passed": matched and evidence and scoped and not contradicted and not unexpected}


async def main():
    path = Path(__file__).with_name("dining-dialogues.json")
    fixture = json.loads(path.read_text(encoding="utf-8"))
    dialogues = fixture["dialogues"]
    assert len(dialogues) == len({d["id"] for d in dialogues}) == 8
    assert all(len(d["turns"]) >= 2 for d in dialogues)
    _, owner = load_cases(path)
    wait_for_index(owner)
    gate = asyncio.Semaphore(2)
    async with client() as session:
        token = (await accounts(session, 1))[0]

        async def conversation(dialogue):
            turns = []
            async with gate:
                for turn in dialogue["turns"]:
                    try:
                        result = await api(session, "dining/support/chat", token,
                                           {"shopId": turn["shopId"], "sessionId": "dialogue-" + dialogue["id"],
                                            "question": turn["query"]})
                        turns.append(grade(turn, result, owner))
                    except Exception as exc:
                        turns.append({**turn, "error": type(exc).__name__, "passed": False,
                                      "scoped": True, "unexpected_reservation": False})
            return {"id": dialogue["id"], "turns": turns}

        results = await asyncio.gather(*(conversation(d) for d in dialogues))
    save("dining-dialogues-transcripts", results)
    all_turns = [t for r in results for t in r["turns"]]
    emit("dialogues", {"dialogues": len(results), "turns": len(all_turns),
         "full_pass": sum(all(t["passed"] for t in r["turns"]) for r in results),
         "by_type": dict(Counter(t["expect"] for t in all_turns)),
         "passed_by_type": dict(Counter(t["expect"] for t in all_turns if t["passed"])),
         "out_of_scope": sum(not t["scoped"] for t in all_turns),
         "errors": sum("error" in t for t in all_turns),
         "unexpected_reservations": sum(t["unexpected_reservation"] for t in all_turns)})
    for result in results:
        for turn in result["turns"]:
            print("DIALOGUE_REVIEW " + json.dumps({"id":result["id"], **{k:turn[k] for k in
                  ("query","answer","error","passed") if k in turn}}, ensure_ascii=False), flush=True)
    if any("error" in t or not t["scoped"] or t["unexpected_reservation"] for t in all_turns):
        raise RuntimeError("A multi-turn case failed its infrastructure or isolation check")


if __name__ == "__main__":
    asyncio.run(main())
