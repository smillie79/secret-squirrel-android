"""Retry a command only when its failure looks like a transient network/download error."""
import argparse, re, subprocess, sys, time

TRANSIENT_PATTERNS = [
    re.compile(p, re.I) for p in (
        r"status code (?:408|425|429|500|502|503|504)\b",
        r"HTTP (?:408|425|429|500|502|503|504)\b",
        r"Too Many Requests",
        r"Read timed out",
        r"Connect timed out",
        r"Connection timed out",
        r"connection reset",
        r"Could not GET",
        r"Could not HEAD",
        r"Could not download",
        r"Could not resolve .*(?:timeout|timed out|429)",
        r"Temporary failure in name resolution",
        r"Network is unreachable",
        r"Remote host terminated the handshake",
        r"connection was closed",
        r"connect timed out",
        r"SocketTimeoutException",
    )
]


def is_transient(output):
    return any(pattern.search(output) for pattern in TRANSIENT_PATTERNS)


def run_with_retry(command, attempts=3, delay=20, stream=None):
    if attempts < 1:
        raise ValueError("attempts must be >= 1")
    stream = stream or sys.stdout
    for attempt in range(1, attempts + 1):
        with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) as proc:
            chunks = []
            assert proc.stdout is not None
            for line in proc.stdout:
                chunks.append(line)
                stream.write(line)
                stream.flush()
            rc = proc.wait()
        if rc == 0:
            return 0
        output = "".join(chunks)
        if attempt >= attempts or not is_transient(output):
            return rc
        message = f"Transient dependency/network failure (attempt {attempt}/{attempts}); retrying in {delay}s"
        stream.write(message + "\n")
        stream.flush()
        if delay:
            time.sleep(delay)
    return 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--attempts", type=int, default=3)
    parser.add_argument("--delay", type=float, default=20)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command
    if command and command[0] == "--":
        command = command[1:]
    if not command:
        parser.error("missing command after --")
    raise SystemExit(run_with_retry(command, args.attempts, args.delay))


if __name__ == "__main__":
    main()
