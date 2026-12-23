"""Shared controller and read-only ECS probe. No credentials in command arguments or logs."""
import base64
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

MAIN = 'com.aliyun.autowonder.auth.federation.IdentityUpgradeCheck'
PASS = 'IDENTITY_PREFLIGHT=PASS'
BLOCKED = 'IDENTITY_PREFLIGHT=BLOCKED'
DIAGNOSTIC = re.compile(
    r'IDENTITY_WARN code=(?:CHECK_ADMIN_PASSWORD|PASSWORD_DISABLED|DEFAULT_REDIRECT)|'
    r'IDENTITY_BLOCK code=(?:CHECK_FAILED|DATABASE_MISMATCH|DEFAULT_UNAVAILABLE|NO_ENTERPRISE_LOGIN|'
    r'NO_RECOVERY_ADMIN|(?:UNKNOWN_PROTOCOL|CONNECTION_INVALID|CREDENTIAL_UNREADABLE|HTTPS_REQUIRED|PROXY_TARGET|ADDRESS_OR_DNS)'
    r' connection=[0-9]{1,20} field=(?:PROTOCOL|DIRECTORY|CLIENT_SECRET|AUTHORIZE|VALIDATE|TOKEN|JWKS|USERINFO|'
    r'FEISHU|DINGTALK|DINGTALK_LEGACY|WECOM))')


def require_legacy(version):
    if not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+', version) or tuple(map(int, version.split('.'))) > (1, 4, 1):
        sys.exit('Target JAR lacks the required identity preflight. Verify the approved release.')


def verify_hash(path, expected):
    value = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            value.update(block)
    if value.hexdigest() != expected:
        raise ValueError('File differs from approved build')


def inspect(path, expected, version):
    verify_hash(path, expected)
    with zipfile.ZipFile(path) as jar:
        if 'BOOT-INF/classes/' + MAIN.replace('.', '/') + '.class' in jar.namelist():
            return 'required'
    require_legacy(version)
    return 'legacy'


def render(jar_sha, env_sha):
    # Signed URLs arrive on stdin. Use the same compressed, quote-free transport
    # as upgrade_remote.py for both native Cloud Assistant adapters.
    jar_url, env_url = sys.stdin.read().splitlines()
    request = json.dumps([jar_url, jar_sha, env_url, env_sha]).encode()
    payload = Path(__file__).read_bytes().replace(b'@@REQUEST@@', base64.b64encode(request))
    packed = base64.b64encode(gzip.compress(payload)).decode()
    print('set -o pipefail; printf %s ' + packed + ' | base64 -d | gzip -d | python3 - probe')


def migration_database(candidate):
    # The migration client reads these keys directly, before Spring applies overrides.
    values = {}
    for line in candidate.read_text(encoding="utf-8").splitlines():
        if not line or line.lstrip().startswith('#'):
            continue
        key, sep, value = line.partition('=')
        if not sep or not re.fullmatch('[A-Z][A-Z0-9_]*', key) or key in values:
            raise ValueError('Invalid environment')
        if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
            value = value[1:-1]
        values[key] = value
    url = values['SPRING_DATASOURCE_URL']
    match = re.fullmatch(r'jdbc:mysql://([a-zA-Z0-9.-]+)(?::([0-9]+))?/([a-zA-Z0-9_]+)(?:[?].*)?', url)
    if not match:
        raise ValueError('Unsupported migration target')
    host, port, database = match.groups()
    result = subprocess.run(
        ['mysql', '-h', host, '-P', port or '3306', '-u', values['SPRING_DATASOURCE_USERNAME'],
         '--batch', '--skip-column-names', '--connect-timeout=10', database],
        input=b"SELECT CONCAT(@@server_uuid, '/', DATABASE());\n", stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL, env=dict(os.environ, MYSQL_PWD=values['SPRING_DATASOURCE_PASSWORD']),
        timeout=20, check=True)
    identity = result.stdout.decode('ascii').strip()
    if not re.fullmatch(r'[a-fA-F0-9-]{36}/' + re.escape(database), identity):
        raise ValueError('Missing migration database identity')
    return identity


def probe():
    jar_url, jar_sha, env_url, env_sha = json.loads(base64.b64decode('@@REQUEST@@'))
    with tempfile.TemporaryDirectory(prefix='aw-identity-', dir='/var/tmp') as folder:
        root = Path(folder)
        jar, candidate = root / 'auto-wonder.jar', root / 'autowonder.env'
        for path, url, expected in ((jar, jar_url, jar_sha), (candidate, env_url, env_sha)):
            subprocess.run(['curl', '--disable', '--fail', '--silent', '--connect-timeout', '10',
                            '--max-time', '700', '--config', '-', '-o', str(path)],
                           input=('url = ' + json.dumps(url) + '\n').encode(),
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
            verify_hash(path, expected)
        candidate.chmod(0o600)
        expected = migration_database(candidate)
        jar.chmod(0o444)
        root.chmod(0o711)
        # PID 1 reads the protected EnvironmentFile with the service's exact
        # escaping rules. ExecStart in the sealed unit does not expand JAVA_OPTS.
        result = subprocess.run([
            'systemd-run', '--quiet', '--wait', '--pipe', '--uid=autowonder', '--gid=autowonder',
            '--property=WorkingDirectory=/var/lib/autowonder', '--property=EnvironmentFile=' + str(candidate),
            '--property=NoNewPrivileges=yes', '--property=ProtectSystem=strict', '--property=ProtectHome=yes',
            '--property=RuntimeMaxSec=120', '/opt/autowonder/runtime/bin/java', '-Dloader.main=' + MAIN,
            '-cp', str(jar), 'org.springframework.boot.loader.PropertiesLauncher', expected],
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=150)
        lines = result.stdout.decode('utf-8', errors='replace').splitlines()
        for line in lines:
            if DIAGNOSTIC.fullmatch(line):
                print(line)
        return result.returncode == 0 and lines.count(PASS) == 1 and BLOCKED not in lines and not any(
            line.startswith('IDENTITY_BLOCK ') for line in lines if DIAGNOSTIC.fullmatch(line))


def verify():
    lines = sys.stdin.read().splitlines()
    for line in lines:
        if DIAGNOSTIC.fullmatch(line):
            print(line, file=sys.stderr)
    if not lines or lines[-1] != PASS or not all(
            line.startswith('IDENTITY_WARN ') and DIAGNOSTIC.fullmatch(line) for line in lines[:-1]):
        sys.exit('Identity preflight blocked. Check administrator access and review docs/enterprise-identity-operations.md.')


if __name__ == '__main__':
    try:
        action = sys.argv[1]
        if action == 'inspect':
            print(inspect(Path(sys.argv[2]), sys.argv[3], sys.argv[4]))
        elif action == 'legacy':
            require_legacy(sys.argv[2])
        elif action == 'render':
            render(*sys.argv[2:])
        elif action == 'verify':
            verify()
        elif action == 'probe':
            # A completed read-only probe has a known outcome even on rejection.
            # Only the controller can authorize staging, after validating stdout.
            print(PASS if probe() else BLOCKED)
        else:
            sys.exit('Unknown identity preflight operation')
    except Exception:
        if sys.argv[1:2] == ['probe']:
            print(BLOCKED)
        else:
            sys.exit('Identity preflight failed. Verify the sealed target and candidate environment.')
