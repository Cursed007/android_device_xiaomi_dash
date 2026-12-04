"""Add the Dash touch file labels when assembling the recovery ramdisk."""
import os
import sys
from pathlib import Path
from tempfile import NamedTemporaryFile

target, fragment = map(Path, sys.argv[1:])
begin = "# BEGIN dash recovery touch contexts\n"
end = "# END dash recovery touch contexts\n"
original = target.read_text()
base, marker, tail = original.partition(begin)
if marker:
    old, closing, rest = tail.partition(end)
    if not closing or begin in old or begin in rest or end in rest:
        raise ValueError("Malformed Dash recovery context section")
    base += rest
elif end in original:
    raise ValueError("Unexpected end of Dash recovery context section")
rules = fragment.read_text()
rows = {line.split()[0] for line in rules.splitlines() if line and not line.startswith("#")}
for line in base.splitlines():
    if line.split() and line.split()[0] in rows:
        raise ValueError(f"Recovery already defines a Dash file label: {line}")
content = base.rstrip("\n") + "\n" + begin + rules.rstrip("\n") + "\n" + end
if content != original:
    with NamedTemporaryFile(mode="w", dir=target.parent, delete=False) as out:
        path = Path(out.name)
        try:
            out.write(content)
            out.flush()
            os.fchmod(out.fileno(), target.stat().st_mode & 0o777)
            os.replace(path, target)
        finally:
            path.unlink(missing_ok=True)
