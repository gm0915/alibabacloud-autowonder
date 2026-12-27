"""Administrative recovery of an existing installation; no enrollment or artifact replacement."""
import contextlib
import fcntl
import hashlib
import json
import os
import plistlib
import re
import stat
import subprocess
import sys
import time
import urllib.parse
import uuid


class MaintenanceError(Exception):
    pass


def private_json(path, owner, limit=1 << 20, private=False):
    if os.path.realpath(path) != path:
        raise MaintenanceError("Installation paths must not contain symbolic links")
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    try:
        info = os.fstat(fd)
        if (not stat.S_ISREG(info.st_mode) or info.st_uid != owner
                or info.st_mode & 0o022 or private and info.st_mode & 0o077
                or info.st_nlink != 1 or info.st_size > limit):
            raise MaintenanceError("Installation ownership or permissions are invalid")
        with os.fdopen(fd, "rb", closefd=False) as source:
            return json.loads(source.read(limit + 1))
    finally:
        os.close(fd)


def platform_url(value):
    parsed = urllib.parse.urlsplit(value)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password
            or parsed.query or parsed.fragment or parsed.path not in ("", "/")
            or any(c in value for c in '\r\n\t "\\')):
        raise MaintenanceError("A plain HTTPS platform origin is required")
    return value.rstrip("/")


def verify_plan(plan, instance, installation):
    if (str(plan.get("runtimeInstanceId")) != str(instance["runtimeInstanceId"])
            or plan.get("installationId") != installation):
        raise MaintenanceError("Platform and local installation identities differ")


def verify_target(plan, action, version, digest):
    if action == "UPGRADE" and (plan.get("action") != action
            or plan.get("targetVersion") != version or plan.get("targetDigest") != digest):
        raise MaintenanceError("The upgrade target changed. Copy a fresh command from the instance page")


@contextlib.contextmanager
def maintenance_lock(root):
    fd = os.open(root + "/client-maintenance.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_uid != os.geteuid() or info.st_mode & 0o077 or info.st_nlink != 1:
            raise MaintenanceError("Invalid maintenance lock ownership")
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise MaintenanceError("Another maintenance command is running for this installation")
        yield
    finally:
        os.close(fd)


def main(argv):
    if len(argv) != 6 or os.geteuid() != 0 or sys.platform != "darwin":
        raise MaintenanceError("Run this macOS maintenance command with administrator permission")
    endpoint, runtime_id, installation, action, version, digest = argv
    endpoint = platform_url(endpoint)
    if (not re.fullmatch(r"[1-9][0-9]{0,18}", runtime_id)
            or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}", installation)
            or action not in ("UPGRADE", "RECONNECT")
            or action == "UPGRADE" and (not version or not re.fullmatch(r"[0-9a-f]{64}", digest))
            or action == "RECONNECT" and (version or digest)):
        raise MaintenanceError("Invalid maintenance command")
    root = "/Library/AutoWonder/instances/" + hashlib.sha256(installation.encode()).hexdigest()[:12]
    directory = os.lstat(root)
    if (os.path.realpath(root) != root or not stat.S_ISDIR(directory.st_mode)
            or directory.st_uid != 0 or directory.st_mode & 0o022):
        raise MaintenanceError("Original installation directory ownership is invalid")
    installation_record = private_json(root + "/installation.json", 0)
    config = installation_record.get("config", {})
    instance = config.get("instanceRef", {})
    label = "com.autowonder.runtime." + installation
    if (config.get("installationId") != installation or config.get("stateRoot") != root
            or str(instance.get("runtimeInstanceId")) != runtime_id
            or instance.get("installationId") != installation
            or installation_record.get("systemUnit") != label):
        raise MaintenanceError("This command belongs to another installation")
    if installation_record.get("desiredState") != "RUNNING":
        raise MaintenanceError("A local stop is pending. Complete that stop before reconnecting; it was not canceled")
    uid = installation_record.get("uid")
    if not isinstance(uid, int) or uid <= 0:
        raise MaintenanceError("Invalid retained service identity")
    plist_path = "/Library/LaunchDaemons/" + label + ".plist"
    if os.path.realpath(plist_path) != plist_path:
        raise MaintenanceError("Service definition must not be a symbolic link")
    info = os.lstat(plist_path)
    if (not stat.S_ISREG(info.st_mode) or info.st_uid != 0 or info.st_mode & 0o022
            or info.st_nlink != 1 or info.st_size > 65536):
        raise MaintenanceError("Service definition ownership is invalid")
    with open(plist_path, "rb") as source:
        service = plistlib.load(source)
    args = service.get("ProgramArguments", [])
    if (service.get("Label") != label or service.get("UserName") != config.get("user")
            or not args or args[0] != root + "/autowonder-shell"
            or args.count("--state-root") != 1
            or args[args.index("--state-root") + 1] != root + "/state"):
        raise MaintenanceError("Service definition and installation do not match")

    with maintenance_lock(root):
        return maintain(endpoint, root, instance, installation, uid, label, plist_path, action, version, digest)


def maintain(endpoint, root, instance, installation, uid, label, plist_path, action, version, digest):
    def request(path, payload=None):
        # Rotation is owned by the Manager. Reload the current private key each time.
        credential = private_json(root + "/state/control-credentials/credentials.json", uid, 32768, private=True)
        if platform_url(credential.get("endpoint", "")) != endpoint:
            raise MaintenanceError("The command URL differs from this installation's saved platform URL")
        token = credential.get("current", "")
        if not token or len(token) > 8192 or re.search(r'[\s"\\]', token):
            raise MaintenanceError("Retained machine credential is invalid")
        curl_config = 'url = "' + endpoint + '/api/runtime-control/v1' + path + '"\nheader = "Authorization: Bearer ' + token + '"\n'
        command = ["/usr/bin/curl", "--silent", "--show-error", "--proto", "=https", "--max-time", "15",
                   "--max-redirs", "0", "--write-out", "\n%{http_code}", "--config", "-"]
        if payload is not None:
            curl_config += 'header = "Content-Type: application/json"\ndata = ' + json.dumps(json.dumps(payload, separators=(",", ":"))) + "\n"
        result = subprocess.run(command, input=curl_config.encode(), stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=18)
        parts = result.stdout.rsplit(b"\n", 1)
        if result.returncode or len(parts) != 2 or not parts[1].startswith(b"2"):
            raise MaintenanceError("Platform maintenance request failed (transport exit %s; HTTP %s)" %
                                   (result.returncode, parts[-1].decode(errors="replace")[-3:]))
        if len(parts[0]) > 1 << 20:
            raise MaintenanceError("Platform response exceeded the size limit")
        response = json.loads(parts[0])
        if response.get("success") is False:
            raise MaintenanceError("Platform rejected maintenance; check the instance page before retrying")
        return response

    plan = request("/client-maintenance")
    verify_plan(plan, instance, installation)
    if action == "UPGRADE" and plan.get("currentVersion") == version and plan.get("managerOnline") and plan.get("lifecycleState") == "READY" and not plan.get("activeOperation"):
        print("Runtime is already connected on the requested version.", flush=True)
        return 0
    verify_target(plan, action, version, digest)
    active = plan.get("activeOperation")
    watch_id = active.get("requestId") if active else None
    blocked = active and active.get("operationType") != "UPGRADE"
    if action == "UPGRADE" and not blocked and not active:
        request_id = "client-upgrade-" + uuid.uuid4().hex
        watch_id = request_id
        print("Submitting upgrade request " + request_id + " to version " + version, flush=True)
        # Do not blindly retry a request whose response was lost. Its ID stays visible.
        request("/client-maintenance/upgrade", {"requestId": request_id, "targetRelease": version, "targetDigest": digest})
    initial_epoch = int(plan.get("managerEpoch") or "0")
    print("Restarting this installation's existing control service; identity and worker configuration are retained.", flush=True)
    present = subprocess.run(["/bin/launchctl", "print", "system/" + label], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0
    command = ["/bin/launchctl", "kickstart", "-k", "system/" + label] if present else ["/bin/launchctl", "bootstrap", "system", plist_path]
    started = subprocess.Popen(command, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    deadline = time.monotonic() + 45
    while started.poll() is None:
        if time.monotonic() >= deadline:
            print("Service restart requested; OS confirmation is still pending. Check the instance page.", flush=True)
            return 2
        print("Waiting for the OS service manager...", flush=True)
        time.sleep(5)
    if started.returncode:
        raise MaintenanceError("The OS service manager rejected the restart (exit %s)" % started.returncode)
    if blocked:
        print("Control service restart requested. Existing " + active["operationType"] + " operation was preserved; wait for it to finish before upgrading.", flush=True)
        return 2
    deadline = time.monotonic() + (300 if action == "UPGRADE" else 90)
    while time.monotonic() < deadline:
        plan = request("/client-maintenance" + ("?requestId=" + urllib.parse.quote(watch_id, safe="") if watch_id else ""))
        verify_plan(plan, instance, installation)
        active = plan.get("activeOperation")
        observed = plan.get("observedOperation")
        phase = observed.get("phase") if observed else active.get("phase") if active else plan.get("lifecycleState")
        print("Maintenance status: %s; reported version: %s" % (phase, plan.get("currentVersion") or "not reported"), flush=True)
        if phase in ("FAILED", "ROLLED_BACK", "CANCELED", "CANCELLED"):
            raise MaintenanceError("Upgrade did not complete. The existing installation was retained; inspect operation history")
        fresh = int(plan.get("managerEpoch") or "0") > initial_epoch
        if fresh and plan.get("managerOnline") and plan.get("lifecycleState") == "READY" and (action != "UPGRADE" or plan.get("currentVersion") == version) and not active:
            print("Runtime connected successfully. Instance ID and worker configurations are unchanged.", flush=True)
            return 0
        if not active and plan.get("lifecycleState") == "STOPPED":
            raise MaintenanceError("The instance is stopped; reconnect does not cancel an accepted stop")
        time.sleep(5)
    print("Maintenance is still pending. Keep the existing instance and inspect its operation history; it was not reported as successful.", flush=True)
    return 2


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except MaintenanceError as failure:
        print("Runtime maintenance failed: " + str(failure), file=sys.stderr)
        sys.exit(1)
    except Exception as failure:
        # Never render raw requests, credential-bearing dictionaries, or response bodies.
        print("Runtime maintenance failed (" + type(failure).__name__ + "); inspect the instance page.", file=sys.stderr)
        sys.exit(1)
