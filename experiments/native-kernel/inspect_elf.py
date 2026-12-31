#!/usr/bin/env python3
"""Check the actual cross-built ARM64 library, not an Android execution test."""
import re
import subprocess
import sys

path, readelf, nm = sys.argv[1:]
def read(tool,*args):
    result = subprocess.check_output([tool,*args,path],text=True)
    print(result,flush=True)
    return result
header = read(readelf,"-h")
assert re.search(r"Class:\s+ELF64",header)
assert re.search(r"Machine:\s+AArch64",header)
assert re.search(r"Type:\s+DYN",header)
segments = read(readelf,"-lW")
loads = [line.split() for line in segments.splitlines() if line.strip().startswith("LOAD ")]
assert loads
for seg in loads:
    offset, vaddr, align = int(seg[1],16), int(seg[2],16), int(seg[-1],16)
    assert align >= 0x4000 and (vaddr-offset) % 0x4000 == 0, seg
dynamic = read(readelf,"-d")
assert "TEXTREL" not in dynamic
assert "RPATH" not in dynamic and "RUNPATH" not in dynamic
needed = re.findall(r"Shared library: \[([^\]]+)\]",dynamic)
# No host GNU libc or private platform dependencies.
assert set(needed) <= {"libc.so","libdl.so","libm.so","liblog.so","libandroid.so","libgcc.so"}, needed
notes = read(readelf,"-n")
symbols = read(nm,"-D","--defined-only")
names = {line.split()[-1] for line in symbols.splitlines() if line.split()}
required = {"tuz_kernel_abi_version","tuz_ease_v1","tuz_crop_v1"}
assert required <= names, required-names
assert {s for s in names if s.startswith("tuz_")} == required
print("PASS: ELF64 AArch64 DYN; 16KiB LOAD alignment; dependencies allowlist; ABI exports.",flush=True)
