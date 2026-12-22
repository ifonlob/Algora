"""Trusted main process of the transient unit, outside the sandbox.

The runner owns the only write end of stdin. Observe hangup without reading
commands, even when the compiler or adapter cannot service its own input.
Exiting the main process triggers systemd's KillMode=control-group.
"""
import os
import select
import subprocess
import sys


def main():
    if sys.argv[1] != "/usr/bin/bwrap":
        return 1
    events = select.poll()
    events.register(0, 0)  # Only POLLHUP, POLLERR or POLLNVAL, never consume input.
    if events.poll(0):
        return 1
    child = subprocess.Popen(sys.argv[1:])
    pidfd = os.pidfd_open(child.pid)
    try:
        events.register(pidfd, select.POLLIN)
        for fd, _ in events.poll():
            if fd == 0:
                # Do not wait on an unresponsive sandbox. systemd owns its lifetime.
                return 1
        return child.wait()
    finally:
        os.close(pidfd)


if __name__ == "__main__":
    sys.exit(main())
