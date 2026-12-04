"""Select the shared revisions used by a particular build variant."""
import json
from pathlib import Path

PROFILE = Path(__file__).resolve().parent / "crdroid-17"


def selected_projects(variant):
    if variant not in ("user", "userdebug"):
        raise ValueError(f"Unsupported Dash build variant: {variant}")
    entries = json.loads((PROFILE / "projects.json").read_text())
    for entry in entries:
        if variant not in entry.get("variants", ("user", "userdebug")):
            # The server may currently have the known debug commit checked out.
            # The private build view must still select and verify the stock base.
            entry["accepted_input_revision"] = entry.pop("revision")
            for key in ("bundle", "sha256", "files"):
                entry.pop(key)
    return entries
