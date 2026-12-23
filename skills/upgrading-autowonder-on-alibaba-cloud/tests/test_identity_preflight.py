"""Offline staging tests. No live services, credentials or cloud resources."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

SCRIPTS = Path(__file__).resolve().parents[1] / 'scripts'
CHECK = SCRIPTS / 'identity_preflight.py'
PWSH = os.getenv('AUTOWONDER_TEST_PWSH') or shutil.which('pwsh') or shutil.which('powershell')
MAIN = 'com.aliyun.autowonder.auth.federation.IdentityUpgradeCheck'


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


class IdentityPreflightTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.env = self.root / 'candidate.env'
        self.env.write_text("SPRING_DATASOURCE_URL='jdbc:mysql://db.internal:3310/aw?useSSL=true'\n"
                            "SPRING_DATASOURCE_USERNAME=fixture\nSPRING_DATASOURCE_PASSWORD=private-canary\n")
        mysql = self.root / 'mysql'
        mysql.write_text("""#!/usr/bin/env python3
import os,sys
assert 'private-canary' not in str(sys.argv) and os.environ['MYSQL_PWD']=='private-canary'
assert 'db.internal' in sys.argv and '3310' in sys.argv and 'aw' in sys.argv and 'fixture' in sys.argv
assert '@@server_uuid' in sys.stdin.read()
print('abc12345-1234-1234-1234-123456789012/aw')
""")
        mysql.chmod(0o700)
        self.jar = self.root / 'auto-wonder.jar'
        with zipfile.ZipFile(self.jar, 'w') as jar:
            jar.writestr('BOOT-INF/classes/' + MAIN.replace('.', '/') + '.class', 'target')
        self.runtime = self.root / 'systemd-run'
        self.runtime.write_text("""#!/usr/bin/env python3
import json, os, pathlib, sys
args = sys.argv[1:]
candidate = pathlib.Path(next(a.split('=', 2)[-1] for a in args if 'EnvironmentFile=' in a))
assert candidate.read_bytes() == pathlib.Path('candidate.env').read_bytes()
assert candidate.stat().st_mode & 0o777 == 0o600
assert pathlib.Path(args[args.index('-cp')+1]).read_bytes() == pathlib.Path('auto-wonder.jar').read_bytes()
pathlib.Path('args').write_text(json.dumps(args))
print('private-canary')
print('IDENTITY_WARN code=PRIVATE_CANARY')
print('IDENTITY_BLOCK code=TOKEN_MISSING connection=123 field=TOKEN secret=private-canary')
print('IDENTITY_PREFLIGHT=PASS',file=sys.stderr)
print(os.environ['OUTPUT'])
sys.exit(int(os.environ['STATUS']))
""")
        self.runtime.chmod(0o700)

    def invoke(self, *args, stdin=''):
        return subprocess.run([sys.executable, str(CHECK), *args], input=stdin, text=True,
                              capture_output=True, timeout=10)

    def test_only_exact_target_jar_enables_gate(self):
        self.assertEqual('required', self.invoke('inspect', self.jar, sha(self.jar), '1.5.0').stdout.strip())
        with zipfile.ZipFile(self.jar, 'w') as jar:
            jar.writestr('BOOT-INF/classes/legacy.class', 'legacy')
        self.assertEqual('legacy', self.invoke('inspect', self.jar, sha(self.jar), '1.4.1').stdout.strip())
        for version in ('', 'unknown', '1.4.2', '1.5.0', '2.0.0'):
            self.assertNotEqual(0, self.invoke('inspect', self.jar, sha(self.jar), version).returncode)
        self.assertNotEqual(0, self.invoke('inspect', self.jar, '0'*64, '1.4.1').returncode)
        self.jar.write_text('broken archive')
        self.assertNotEqual(0, self.invoke('inspect', self.jar, sha(self.jar), '1.4.1').returncode)

    def execute(self, output, code, env_sha=None):
        wire = self.invoke('render', sha(self.jar), env_sha or sha(self.env),
                           stdin=self.jar.as_uri()+'\n'+self.env.as_uri()+'\n')
        self.assertEqual(0, wire.returncode, wire.stderr)
        self.assertLess(len(wire.stdout), 16000)
        self.assertNotIn('file:', wire.stdout)
        env = dict(os.environ, OUTPUT=output, STATUS=str(code), PATH=str(self.root)+os.pathsep+os.environ['PATH'])
        remote = subprocess.run(['bash','-c',wire.stdout], cwd=self.root, env=env,
                                text=True, capture_output=True, timeout=15)
        self.assertNotIn('private-canary', remote.stdout + remote.stderr)
        self.assertNotIn('PRIVATE_CANARY', remote.stdout + remote.stderr)
        self.assertEqual(0, remote.returncode, remote.stderr)
        checked = self.invoke('verify', stdin=remote.stdout)
        self.assertNotIn('private-canary', checked.stderr+checked.stdout)
        return checked

    def test_service_identity_jdk_and_environment_with_positive_stdout_evidence(self):
        result = self.execute('IDENTITY_WARN code=CHECK_ADMIN_PASSWORD\nIDENTITY_PREFLIGHT=PASS', 0)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('CHECK_ADMIN_PASSWORD', result.stderr)
        args = json.loads((self.root/'args').read_text())
        for item in ['--uid=autowonder','--gid=autowonder','--property=WorkingDirectory=/var/lib/autowonder',
                     '--wait','--pipe','--quiet','/opt/autowonder/runtime/bin/java','-Dloader.main='+MAIN,
                     'org.springframework.boot.loader.PropertiesLauncher','abc12345-1234-1234-1234-123456789012/aw']:
            self.assertIn(item, args)
        self.assertNotIn('private-canary', str(args))
        self.assertFalse(Path(args[args.index('-cp')+1]).exists())

    def test_failure_never_uses_untrusted_output_or_stderr_as_pass(self):
        for output,code in [('IDENTITY_PREFLIGHT=PASS',1),('prefix IDENTITY_PREFLIGHT=PASS',0),
                            ('IDENTITY_PREFLIGHT=PASS ',0),('',0),('IDENTITY_PREFLIGHT=BLOCKED',0),
                            ('IDENTITY_PREFLIGHT=BLOCKED\nIDENTITY_PREFLIGHT=PASS',0)]:
            with self.subTest(output=output,code=code):
                self.assertNotEqual(0, self.execute(output, code).returncode)
        failure = self.execute('IDENTITY_BLOCK code=HTTPS_REQUIRED connection=123 field=TOKEN\nIDENTITY_PREFLIGHT=BLOCKED', 2)
        self.assertNotEqual(0, failure.returncode)
        self.assertIn('HTTPS_REQUIRED connection=123 field=TOKEN', failure.stderr)
        self.assertIn('enterprise-identity-operations.md', failure.stderr)
        for diagnostic in ('CONNECTION_INVALID connection=42 field=PROTOCOL',
                           'ADDRESS_OR_DNS connection=42 field=DIRECTORY'):
            mixed = self.execute('IDENTITY_BLOCK code=' + diagnostic + '\nIDENTITY_PREFLIGHT=PASS', 0)
            self.assertNotEqual(0, mixed.returncode)
            self.assertIn(diagnostic, mixed.stderr)

    def test_ambiguous_migration_database_stops_before_java(self):
        with self.env.open('a') as target:
            target.write('SPRING_DATASOURCE_URL=jdbc:mysql://different/other\n')
        self.assertNotEqual(0, self.execute('IDENTITY_PREFLIGHT=PASS', 0).returncode)
        self.assertFalse((self.root/'args').exists())

    def test_hash_mismatch_stops_before_java(self):
        self.assertNotEqual(0, self.execute('IDENTITY_PREFLIGHT=PASS', 0, '0'*64).returncode)
        self.assertFalse((self.root/'args').exists())

    def test_bash_checks_all_nodes_before_any_install(self):
        source = (SCRIPTS/'internal/release-transfer.sh').read_text()
        prefix = source[source.index('invocations=()'):source.index('  generate_node_urls\n  if ')]
        test = '''
set -euo pipefail
UPGRADE_SKILL_DIR=$1
release_dir=$2
jar_hash=$3
env_hash=$4
release_version=1.5.0
transfer_scope=upgrade
stage_only=true
instances=(i-first i-last)
bucket=bucket prefix=prefix runtime_endpoint=endpoint region=region
die() { echo "$*" >&2; exit 1; }
ossutil_presign() { OSSUTIL_PRESIGNED_URL="https://example.invalid/object"; }
run_cloud_command() {
  echo "probe $1" >&2
  [[ "$1" != i-last ]] || die "blocked second node"
}
''' + prefix + '  echo "install $instance" >&2\ndone'
        result = subprocess.run(['bash','-c',test,'bash',str(SCRIPTS.parent),str(self.root),sha(self.jar),sha(self.env)],
                                text=True, capture_output=True)
        self.assertIn('probe i-first\nprobe i-last\nblocked second node',result.stderr)
        self.assertNotEqual(0,result.returncode)
        self.assertNotIn('install',result.stderr)

    @unittest.skipUnless(PWSH, 'PowerShell unavailable')
    def test_powershell_blocks_last_node_before_any_install(self):
        source = (SCRIPTS/'stage-upgrade.ps1').read_text()
        body = source[source.index('    # Check the entire inventory'):source.index('        $request=New-UpgradeRemoteRequest')]
        script = self.root/'test.ps1'
        shutil.copyfile(CHECK, self.root/CHECK.name)
        script.write_text("""
$ErrorActionPreference='Stop'
function Refresh-ApprovedUpgradeTargets { param($Manifest) $data }
function Assert-UpgradeBackupCoverage { param($Data) }
function Get-ManifestInstanceIds { param($Data) 'i-first';'i-last' }
function Invoke-UpgradeOss { 'https://example.invalid/object' }
function Invoke-AutoWonderCloudCommand {
    param($ManifestData,$InstanceId,$Script,$ManifestPath,$Operation)
    [Console]::Error.WriteLine("probe $InstanceId")
    if ($InstanceId -eq 'i-last') { return @{output='IDENTITY_PREFLIGHT=BLOCKED'} }
    return @{output='IDENTITY_PREFLIGHT=PASS'}
}
$planFingerprint='plan'
$data=@{releaseVersion='1.5.0';upgrade=@{planFingerprint=$planFingerprint;environmentSha256='ENV_SHA'}}
$release=@{artifacts=@{'auto-wonder.jar'=@{sha256='JAR_SHA'}}}
$paths=@{'auto-wonder.jar'=(Join-Path $PSScriptRoot 'auto-wonder.jar')}
""" .replace('JAR_SHA',sha(self.jar)).replace('ENV_SHA',sha(self.env)) + body +
                          '        [Console]::Error.WriteLine("install $instanceId")\n}\n')
        result = subprocess.run([PWSH,'-NoProfile','-File',script],capture_output=True,text=True)
        self.assertIn('probe i-first\nprobe i-last',result.stderr)
        self.assertNotEqual(0,result.returncode)
        self.assertNotIn('install i-',result.stderr)

    @unittest.skipUnless(PWSH, 'PowerShell unavailable')
    def test_powershell_staging_requires_bound_probe_evidence(self):
        script = self.root/'gate.ps1'
        script.write_text("""
$ErrorActionPreference='Stop'
. 'COMMON'
function Assert-UpgradeBackupCoverage { param($Data) }
function Get-ManifestInstanceIds { param($Data) 'i-one' }
$stage=@{status='verified';commit='target';planFingerprint='plan';nodes=@(@{instanceId='i-one'})}
$upgrade=@{staging=$stage;toCommit='target';planFingerprint='plan';targetRecommendedRuntimeVersion='1.2.3';
    environmentSha256='ENV_SHA';release=@{artifacts=@{'auto-wonder.jar'=@{sha256='JAR_SHA'}}}}
$data=@{releaseVersion='1.5.0';upgrade=$upgrade;runtimeConfig=@{prepared=$true;recommendedRuntimeVersion='1.2.3';candidateSha256='ENV_SHA';planFingerprint='plan'}}
function Expect-Blocked {
    try { Assert-UpgradeStaging $data } catch { return }
    throw 'unverified staging was accepted'
}
Expect-Blocked
$stage.identityPreflight='passed'
$stage.jarSha256='JAR_SHA'
$stage.envSha256='ENV_SHA'
Assert-UpgradeStaging $data
$stage.identityPreflight='legacy'
Expect-Blocked
$stage.identityPreflight='passed'
$stage.jarSha256='other'
Expect-Blocked
$stage.jarSha256='JAR_SHA'
$stage.envSha256='other'
Expect-Blocked
""".replace('COMMON',str(SCRIPTS/'windows-upgrade-common.ps1')).replace('JAR_SHA',sha(self.jar)).replace('ENV_SHA',sha(self.env)))
        result = subprocess.run([PWSH,'-NoProfile','-File',script],capture_output=True,text=True)
        self.assertEqual(0,result.returncode,result.stderr)

    def test_stage_is_required_before_stop_migration_noop_and_activation(self):
        posix = (SCRIPTS/'internal/operations.sh').read_text()
        windows = (SCRIPTS/'upgrade-operations.ps1').read_text()
        for phase, posix_mutation, windows_mutation in (
                ('maintenance-stop', 'systemctl stop', "status='stopping'"),
                ('database-migrate', 'if [[ "$pending_count" == 0 ]]', 'if ($pending.Count -eq 0)'),
                ('rolling-upgrade', 'ln -sfn', 'Invoke-UpgradePayload')):
            bash = posix.split('  '+phase+')\n',1)[1]
            ps = windows.split("    '"+phase+"' {",1)[1]
            self.assertLess(bash.index('require_current_upgrade_staging'), bash.index(posix_mutation))
            self.assertLess(ps.index('Assert-UpgradeStaging'), ps.index(windows_mutation))

    def test_download_keeps_signed_urls_out_of_process_arguments(self):
        binary = self.root / 'curl'
        binary.write_text('#!/bin/sh\ncase "$*" in *file:*) exit 95;; esac\nexec "'+shutil.which('curl')+'" "$@"\n')
        binary.chmod(0o700)
        self.assertEqual(0, self.execute('IDENTITY_PREFLIGHT=PASS', 0).returncode)
