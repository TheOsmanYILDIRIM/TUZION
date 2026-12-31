#!/usr/bin/env python3
"""Identical native ABI tests for each compiled host library, no mock backend."""
import ctypes as C
import math
import random
import struct
import sys
from pathlib import Path

def f32(v):
    return struct.unpack("<f", struct.pack("<f", v))[0]

def decode(result):
    return result >> 32, struct.unpack("<f", struct.pack("<I", result & 0xffffffff))[0]

nan, inf = float("nan"), float("inf")
ease = [
    ((-3., 0), 1, 0.), ((-0., 0), 1, 0.), ((0.25, 0), 1, .25),
    ((.25, 1), 1, .15625), ((.5, 1), 1, .5), ((.75, 1), 1, .84375),
    ((1., 1), 1, 1.), ((2., 1), 1, 1.), ((-1., 1), 1, 0.),
    ((nan, 0), 2, 0.), ((inf, 1), 2, 0.), ((-inf, 1), 2, 0.),
    ((.5, 2), 2, 0.), ((.5, 0xffffffff), 2, 0.),
    ((f32(3.4028234663852886e38), 0), 1, 1.),
    ((f32(-3.4028234663852886e38), 0), 1, 0.),
]
crop = [
    ((2., 1., 0., 0, 0), 1, .5), ((2., 1., 0., 0, 1), 1, .25),
    ((2., 1., -2., 0, 1), 1, 0.), ((2., 1., 2., 0, 1), 1, .5),
    ((2., 1., 1., 1, 0), 1, 1.), ((2., 1., 1., 1, 1), 1, 0.),
    ((1., 2., 0., 1, 0), 1, .5), ((1., 2., 1., 1, 1), 1, .5),
    ((1., 1., -1., 0, 0), 1, 1.), ((1., 1., 1., 1, 1), 1, 0.),
    ((64., 1/64, 0., 0, 0), 1, 1/4096),
    ((1/64, 64., 1., 1, 1), 1, 1-1/4096),
    ((0., 1., 0., 0, 0), 2, 0.), ((1., -1., 0., 0, 0), 2, 0.),
    ((65., 1., 0., 0, 0), 2, 0.), ((1., 1/128, 0., 0, 0), 2, 0.),
    ((nan, 1., 0., 0, 0), 2, 0.), ((1., nan, 0., 0, 0), 2, 0.),
    ((1., 1., nan, 0, 0), 2, 0.), ((1., inf, 0., 0, 0), 2, 0.),
    ((1., 1., -inf, 0, 0), 2, 0.), ((1., 1., 0., 2, 0), 2, 0.),
    ((1., 1., 0., 0, 2), 2, 0.),
]
rng = random.Random(1729)
for _ in range(512):
    t = f32(rng.uniform(-2, 2))
    u = min(1., max(0., t))
    curve = rng.randrange(2)
    ease.append(((t, curve), 1, u if curve == 0 else u*u*(3-2*u)))
    a, b = [f32(2**rng.uniform(-6, 6)) for _ in range(2)]
    pan = f32(rng.uniform(-2, 2))
    for axis in (0, 1):
        span = min(1., b/a if axis == 0 else a/b)
        crop.extend([((a,b,pan,axis,0),1,span),
                     ((a,b,pan,axis,1),1,(1-span)*(min(1,max(-1,pan))+1)*.5)])

def run(path, blood):
    lib = C.CDLL(str(Path(path).resolve()))
    trap = None
    if blood:
        lib.blood_thread_enter.argtypes = []
        lib.blood_thread_enter.restype = C.c_int32
        lib.blood_thread_leave.argtypes = []
        lib.blood_thread_leave.restype = None
        lib.blood_last_trap_code.argtypes = []
        lib.blood_last_trap_code.restype = C.c_int32
        assert lib.blood_thread_enter() == 0, "thread enter failed"
        trap = lib.blood_last_trap_code
    def checked(fn, *args):
        result = fn(*args)
        if trap is not None:
            code = trap()
            assert code == 0, (fn.__name__, args, "Blood runtime trap", code)
        return result
    try:
        lib.tuz_kernel_abi_version.argtypes = []
        lib.tuz_kernel_abi_version.restype = C.c_uint32
        assert checked(lib.tuz_kernel_abi_version) == 1
        lib.tuz_ease_v1.argtypes = [C.c_float,C.c_uint32]
        lib.tuz_crop_v1.argtypes = [C.c_float,C.c_float,C.c_float,C.c_uint32,C.c_uint32]
        for fn, vectors in ((lib.tuz_ease_v1,ease),(lib.tuz_crop_v1,crop)):
            fn.restype = C.c_uint64
            for args, status, expected in vectors:
                raw = checked(fn,*args)
                s, value = decode(raw)
                assert s == status, (fn.__name__,args,s,status)
                if s == 2:
                    assert raw == 2 << 32, (fn.__name__,args,raw)
                else:
                    assert math.isfinite(value) and 0 <= value <= 1
                    assert math.isclose(value,expected,rel_tol=0,abs_tol=2e-7), (fn.__name__,args,value,expected)
        # Verify nondecreasing smoothstep with actual exported code.
        values = [decode(checked(lib.tuz_ease_v1, i/1024, 1))[1] for i in range(1025)]
        assert values[0] == 0 and values[-1] == 1 and all(a <= b for a,b in zip(values,values[1:]))
        print(f"PASS {path}: {len(ease)} ease + {len(crop)} crop + 1025 monotonic samples; abs tolerance 2e-7")
    finally:
        if blood:
            lib.blood_thread_leave()

if __name__ == "__main__":
    assert len(sys.argv) == 3 and sys.argv[1] in ("rust","blood")
    run(sys.argv[2], sys.argv[1] == "blood")
