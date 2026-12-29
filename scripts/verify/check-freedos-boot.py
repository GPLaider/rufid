#!/usr/bin/env python3
"""Require the unmodified FreeDOS payload to reach FreeCOM on a virtual USB disk."""

import argparse
import json
import shutil
import subprocess
import tempfile
import threading
import time
from pathlib import Path


def boot(directory: Path, capacity_mib: int) -> None:
    command = [
        "qemu-system-x86_64", "-machine", "pc,accel=tcg", "-m", "64M",
        "-nic", "none", "-display", "none", "-qmp", "stdio", "-no-reboot",
        "-device", "qemu-xhci",
        "-drive", "if=none,id=stick,format=raw,snapshot=on,file=stick.img",
        "-device", "usb-storage,drive=stick,bootindex=1",
    ]
    with subprocess.Popen(command, cwd=directory, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, text=True) as vm:
        def receive() -> dict:
            line = vm.stdout.readline()
            if not line:
                raise RuntimeError("QEMU exited or timed out before the FreeDOS prompt")
            return json.loads(line)

        def execute(name: str, **arguments) -> None:
            vm.stdin.write(json.dumps({"execute": name, "arguments": arguments}) + "\n")
            vm.stdin.flush()
            while True:
                reply = receive()
                if "error" in reply:
                    raise RuntimeError(str(reply["error"]))
                if "return" in reply:
                    return

        # A stalled QMP operation must also finish within the test timeout.
        watchdog = threading.Timer(45, vm.kill)
        watchdog.start()
        try:
            if "QMP" not in receive():
                raise RuntimeError("Missing QEMU monitor greeting")
            execute("qmp_capabilities")
            deadline = time.monotonic() + 35
            screen = ""
            while time.monotonic() < deadline:
                time.sleep(0.25)
                # SeaBIOS text mode has 80 x 25 character/attribute pairs.
                execute("pmemsave", val=0xB8000, size=80 * 25 * 2, filename="screen.bin")
                text = (directory / "screen.bin").read_bytes()[::2].decode("cp437")
                screen = "\n".join(text[i:i + 80].rstrip() for i in range(0, len(text), 80))
                if "FreeCom version" in screen and r"C:\>" in screen:
                    print(screen.strip())
                    print(f"FreeDOS reached the shell on a {capacity_mib} MiB USB disk.")
                    return
                if "Bad or missing Command Interpreter" in screen:
                    break
            raise SystemExit(f"FreeDOS did not reach the command prompt.\n{screen.strip()}")
        finally:
            if vm.poll() is None:
                vm.kill()
            watchdog.cancel()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", type=Path)
    parser.add_argument("--capacity-mib", type=int, default=8192)
    args = parser.parse_args()
    if not args.image.is_file() or args.image.stat().st_size != 32 * 1024 * 1024:
        parser.error("Expected a 32 MiB FreeDOS image file")
    if not 32 <= args.capacity_mib <= 65536:
        parser.error("Virtual capacity must be between 32 and 65536 MiB")
    with tempfile.TemporaryDirectory(prefix="rufid-freedos-") as path:
        directory = Path(path)
        image = directory / "stick.img"
        shutil.copyfile(args.image, image)
        with image.open("r+b") as stream:
            stream.truncate(args.capacity_mib * 1024 * 1024)
        boot(directory, args.capacity_mib)


if __name__ == "__main__":
    main()
