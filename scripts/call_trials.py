#!/usr/bin/env python3
"""Summarise local physical trials. No device access, uploads, names or logcat."""
import csv
import itertools
import math
import statistics
import sys
from collections import defaultdict

HEADER = ['caller', 'receiver', 'state', 'trial', 'ring_ms', 'answer_to_audio_ms', 'result']
PAIRS = [('Pixel', 'Blackview'), ('S24', 'Blackview'), ('Blackview', 'Pixel'), ('Blackview', 'S24')]
MODES = ['unlocked', 'locked']
RESULTS = {'pass', 'no_ring', 'unanswered', 'stalled', 'one_way', 'dropped'}


def template(out):
    writer = csv.writer(out)
    writer.writerow(HEADER)
    for (a, b), mode, trial in itertools.product(PAIRS, MODES, range(1, 6)):
        writer.writerow([a, b, mode, trial, '', '', ''])


def report(source):
    rows = csv.reader(source)
    if next(rows, None) != HEADER:
        raise ValueError("unexpected header")
    groups = defaultdict(dict)
    seen = set()
    for line, row in enumerate(rows, 2):
        if len(row) != len(HEADER):
            raise ValueError(f"line {line} has the wrong column count")
        a, b, state, trial, ring, audio, result = (x.strip() for x in row)
        key = (a, b, state, trial)
        if ((a, b) not in PAIRS or state not in MODES
                or trial not in ('1', '2', '3', '4', '5') or key in seen):
            raise ValueError(f"invalid or repeated trial at line {line}")
        seen.add(key)
        if not (ring or audio or result):
            continue
        if result not in RESULTS or any(x and not (x.isascii() and x.isdigit()) for x in (ring, audio)):
            raise ValueError(f"invalid result or time at line {line}")
        if ((result == 'pass' and not (ring and audio)) or
                (result == 'no_ring' and (ring or audio)) or
                (audio and (not ring or result in ('unanswered', 'stalled')))):
            raise ValueError(f"inconsistent measurements at line {line}")
        groups[a, b, state][trial] = (result, ring, audio)

    complete = True
    for (a, b), mode in itertools.product(PAIRS, MODES):
        rows = list(groups[a, b, mode].values())
        passed = sum(r == 'pass' for r, _, _ in rows)
        print(f"{a} -> {b} {mode}: {passed} passed, {len(rows)-passed} failed, {5-len(rows)} pending")
        complete &= passed == 5
    for mode in MODES:
        samples = [v for k, g in groups.items() if k[2] == mode for v in g.values()]
        for index, name in [(1, 'dial to ring'), (2, 'answer to audio')]:
            times = sorted(int(v[index]) for v in samples if v[index])
            if times:
                rank = math.ceil(.95 * len(times)) - 1
                print(f"{mode} {name} ms: n={len(times)}, median={statistics.median(times)}, p95={times[rank]}")
    return 0 if complete else 1


if __name__ == '__main__':
    if sys.argv[1:] == ['--template']:
        template(sys.stdout)
    elif len(sys.argv) == 2:
        try:
            with open(sys.argv[1], encoding='utf-8-sig', newline='') as source:
                sys.exit(report(source))
        except (ValueError, OSError, csv.Error) as exc:
            sys.exit(f"Cannot read trial data: {exc}")
    else:
        sys.exit("Usage: call_trials.py --template | trials.csv")
