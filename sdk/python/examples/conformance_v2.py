"""v2 conformance program for stand-in/conformance.mjs --v2 (see spec/v2/conformance.json).

node stand-in/conformance.mjs --v2 -- python3 sdk/python/examples/conformance_v2.py
"""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))

from supertext import v2


def main() -> int:
    request = json.load(sys.stdin.buffer)
    client = v2.SupertextClient(
        os.environ.get("SUPERTEXT_API_KEY", ""),
        base_url=os.environ.get("SUPERTEXT_API_URL") or v2.LIVE_BASE_URL,
        poll_interval=0.1,
    )
    segments = {s["key"]: v2.Segment(s["text"], bool(s.get("html", False))) for s in request["segments"]}
    options: dict[str, object] = {}
    if "maxCharacters" in request:
        options["max_characters"] = request["maxCharacters"]
    try:
        translations = client.translate_texts(
            segments,
            request["targetLang"],
            request.get("sourceLang"),
            request.get("politeness") or "default",
            **options,  # type: ignore[arg-type]
        )
        output: dict[str, object] = {"translations": translations}
    except v2.SupertextError as error:
        output = {"error": {"code": error.code, "status": error.status}}
    json.dump(output, sys.stdout)
    sys.stdout.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
