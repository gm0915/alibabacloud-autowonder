"""Cross-check offline scene receipts against the *active* Community lifecycle.

The reviewed local runner is trusted for its signed-off scenario results, observed
DB ownership, and process/control receipts. No matching by severity, wall-clock
overlap, or message alone. Only exact copies of proven stdout rows may be joined
in the rolling appender. Nothing here creates an HTTP request ID.
"""
from collections import Counter, defaultdict
from datetime import datetime, timezone
import hashlib
import os
from pathlib import Path
import re
import subprocess

SOURCE = 'ed86296ffdce0b913c3e4a57560ed50419644569'
EMPTY = hashlib.sha256(b'{\n  "usage": []\n}\n').hexdigest()
UUID = r'[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}'
DIGEST = re.compile('[a-f0-9]{64}')
NUMBER = r'([1-9][0-9]*)'
UPGRADES = {'executor.upgrade-capability', 'legacy.executor-upgrade-capability'}
# Immutable scenario contracts for this reviewed input. Each entry describes
# the number of raw transport closes per distinct client and the number of
# accepted uploads per distinct optional empty artifact. Repeated requests
# need independent successful receipts. More OR fewer events require review.
PROFILES = {
    'chief.official-capabilities': ([1], []),
    'closure.normal': ([1, 1], [2, 2]),
    'conversation.actor-permissions': ([1], []),
    'conversation.answer-delivery': ([2], []),
    'conversation.usage-persistence': ([1], []),
    'dispatch.workflow-round-restart': ([1], [1, 1, 2]),
    'executor.compatibility-upgrade': ([1, 1, 1, 3, 3], []),
    'executor.upgrade-capability': ([1]*5 + [2]*6 + [3], [2]),
    'failure-history.multi-round': ([1], [2]),
    'legacy.executor-compatibility-upgrade': ([3, 3], []),
    'legacy.executor-upgrade-capability': ([1, 1] + [2]*6 + [3], [2]),
    'managed.bindings': ([1]*4, []),
    'managed.busy-upgrade': ([2], []),
    'managed.chief-official-capabilities': ([1]*3, []),
    'managed.closure-normal': ([1]*3, [2]),
    'managed.compatibility-upgrade': ([2], []),
    'managed.conversation-actor-permissions': ([1]*3, []),
    'managed.conversation-answer-delivery': ([1, 1, 3], []),
    'managed.conversation-usage-persistence': ([1, 1, 2], []),
    'managed.failure-history-multi-round': ([1]*3, [2]),
    'managed.gc-retention': ([1, 1], []),
    'managed.log-retention': ([1, 3], []),
    'managed.log-rotation': ([1, 2, 2, 7], []),
    'managed.prompt-tool-boundary': ([1]*3, [2]),
    'managed.real-qoder-delivery': ([1]*3, []),
    'managed.task-data-script-context': ([1]*3, [2]),
    'managed.trace-backpressure-final-answer': ([1, 1, 3], [2, 2]),
    'managed.trace-usage-fallback': ([1]*3, [2]),
    'managed.upgrade-capability': ([2], []),
    'managed.workflow-round-restart': ([1]*3, [1, 1, 2]),
    'runtime.gc-retention': ([1]*3, []),
    'runtime.prompt-tool-boundary': ([1], [2]),
    'runtime.real-qoder-delivery': ([1, 1], []),
    'runtime.task-data-script-context': ([1], [2]),
    'runtime.trace-backpressure-final-answer': ([2], [2, 2]),
    'runtime.trace-usage-fallback': ([2], [2]),
}


def require(condition, why='invalid scene evidence'):
    if not condition:
        raise ValueError(why)


def number(value):
    return type(value) is int and 0 < value < 2**64


def epoch(value):
    return datetime.strptime(value, '%Y-%m-%d %H:%M:%S,%f').replace(tzinfo=timezone.utc).timestamp()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def check_result(result, proof, run_id, head, runtime_hash):
    require(result['scene'] == proof['scene'] and result['runId'] == run_id)
    require(result['verdict'] == 'PASS' and type(result['exitCode']) is int and result['exitCode'] == 0)
    require(result['started'] == proof['started'])
    scene = proof['scene']
    linux = scene in ('runtime.trace-backpressure-final-answer', 'legacy.executor-compatibility-upgrade',
                      'legacy.executor-upgrade-capability')
    managed = scene.startswith('managed.') or scene in ('runtime.gc-retention', 'executor.compatibility-upgrade',
                                                       'executor.upgrade-capability')
    require(('platform' in result) == managed and ('cleanupConfirmed' in result) == linux)
    require(('cleanup' in result) == (not managed and not linux))
    require(result.get('ready', True) is True and result.get('restored', True) is True)
    require(result.get('runtimeManifest', runtime_hash) == runtime_hash)
    needs_model = scene in {
        'chief.official-capabilities', 'conversation.usage-persistence', 'runtime.real-qoder-delivery',
        'managed.chief-official-capabilities', 'managed.conversation-usage-persistence',
        'managed.busy-upgrade', 'managed.bindings', 'managed.compatibility-upgrade',
        'managed.upgrade-capability', 'managed.real-qoder-delivery', 'executor.compatibility-upgrade',
        'legacy.executor-compatibility-upgrade',
    }
    require(result['realModel'] is needs_model)
    if managed:
        require(result['platform'] == head and result['upstream'] == SOURCE)
        require(result['ready'] is True and result['restored'] is True)
        require(DIGEST.fullmatch(result['digests']['evidence/worker-result.json']))
        require(result['finished'] == proof['finished'])
    else:
        require(result['candidate'] == head and result['source'] == SOURCE)
        require(result['runtimeManifest'] == runtime_hash)
        require(result['started'] + result['seconds'] == proof['finished'])
        if linux:
            require(result['ready'] is True and result['cleanupConfirmed'] is True)
            require(DIGEST.fullmatch(result['receipts']['worker-result.json']['sha256']))
        else:
            require(result['cleanup']['failures'] == [] and DIGEST.fullmatch(result['sha256']))


def refusal(line, proof):
    stamp, level, rid, endpoint, logger, _, msg = line.split('|', 6)
    require((level, rid, endpoint, logger) == ('WARN', '', '', 'ExecutorUpdateService'))
    require(proof['startedAt'] <= epoch(stamp) <= proof['finishedAt'])
    match = re.fullmatch(rf'executor upgrade gave up executorId={NUMBER} requestId=({UUID}) '
                         r'(reason=unsupported target version "(?:dev)?")', msg.strip())
    require(match and number(proof['executorId']) and int(match[1]) == proof['executorId'])
    require(len(proof['cases']) == 2 and [x['reason'] for x in proof['cases']] == [
        'unsupported target version ""', 'unsupported target version "dev"'])
    require({'requestId': match[2], 'reason': match[3][7:]} in proof['cases'])
    return match[2]


def upload(request, rows, artifacts):
    """Join the authenticated upload, exact object, accepted receipt and HTTP completion."""
    require(re.fullmatch(UUID, request))
    records = [(i, parts) for i, parts in rows if parts[3]]
    warnings = [(i, p) for i, p in records if p[1] in ('WARN', 'ERROR')]
    require(len(warnings) == 1)
    pos, warning = warnings[0]
    require(warning[1] == 'WARN' and warning[4] == 'DispatchAiUsageService')
    m = re.fullmatch(rf'usage artifact ingest skipped artifactId={NUMBER} ossRef=[a-z0-9.-]+/t/{NUMBER}'
                     rf'/workitem/{NUMBER}/dispatch/{NUMBER}/objects/sha256/{EMPTY}/observability/usage\.json '
                     r'workitemId=\3 dispatchId=\4 reason=no_entries', warning[6].strip())
    require(m, 'unexpected usage shape or contents')
    artifact, tenant, work, dispatch = map(int, m.groups())
    require(artifacts.get(artifact) == (tenant, work, dispatch), 'usage ownership')
    path = f'/api/daemon/dispatches/{dispatch}/artifacts'
    require(all(p[3] == 'POST '+path for _, p in records))

    def one(logger, pattern):
        found = [i for i, p in records if p[1] == 'INFO' and p[4] == logger and re.fullmatch(pattern, p[6].strip())]
        require(len(found) == 1, 'missing or repeated upload checkpoint')
        return found[0]

    header = [(i, p[6].strip()) for i, p in records if p[4] == 'DaemonArtifactController'
              and p[1] == 'INFO' and p[6].startswith('artifact upload request ')]
    require(len(header) == 1)
    count = re.fullmatch(rf'artifact upload request dispatchId={dispatch} fileCount={NUMBER}', header[0][1])
    require(count)
    files = [(i, p[6].strip()) for i, p in records if p[1] == 'INFO' and p[4] == 'DaemonArtifactController'
             and p[6].startswith('artifact uploaded ')]
    require(len(files) == int(count[1]) and all(msg.startswith(f'artifact uploaded dispatchId={dispatch} ')
                                               for _, msg in files))
    traces = [i for i, msg in files if ' path=observability/trace.json ' in msg]
    auth = [(i, p[6].strip()) for i, p in records if p[1] == 'INFO' and p[4] == 'DaemonUploadAuthenticator'
            and p[6].startswith('upload auth ok ')]
    # The controller revalidates the executor under the dispatch lock for a trace archive.
    require(len(traces) <= 1 and len(auth) == 1 + len(traces))
    require(all(msg == f'upload auth ok dispatchId={dispatch} tenantId={tenant} workitemId={work}' for _, msg in auth))
    require(header[0][0] < auth[0][0] < files[0][0])
    if traces:
        require(traces[0] < auth[1][0] < next((i for i, _ in files if i > traces[0]), records[-1][0]))
    up = one('DaemonArtifactController', rf'artifact uploaded dispatchId={dispatch} path=observability/usage\.json type=TELEMETRY size=18')
    ack = one('DaemonArtifactController', rf'artifact upload receipt prepared dispatchId={dispatch} receiptCount={count[1]} acceptedCount={count[1]} rejectedCount=0 bodyType=Map')
    completions = [i for i, p in records if p[4] == 'BizLoggerFilter'
                   and p[6].startswith('artifact upload http completed ')]
    require(len(completions) == 1)
    completed = one('BizLoggerFilter', (
        rf'artifact upload http completed requestPath={path} requestId={request} status=200 '
        r'contentType=application/json contentEncoding=null streamBytes=[1-9][0-9]* '
        r'firstNonWhitespaceByte=123 writerUsed=false containerResponse=false committed=true '
        r'asyncStarted=false exceptionType=none elapsedMs=[0-9]+'))
    done = one('BizLoggerFilter', rf'Response finished requestPath={path} status=200 elapsedMs=[0-9]+')
    require(auth[-1][0] < ack and files[-1][0] < ack and up < pos < ack < completed < done, 'usage order')
    return pos, artifact


def scene_claims(proof, records, stdout):
    scene = proof['scene']
    require(scene in PROFILES)
    clients, artifacts = {}, {}
    for ex, tenant, agent in proof['executors']:
        require(all(map(number, (ex, tenant, agent))) and ex not in clients)
        clients[ex] = (tenant, agent)
    for art, tenant, work, dispatch, ex in proof['artifacts']:
        require(all(map(number, (art, tenant, work, dispatch, ex))))
        require(art not in artifacts and ex in clients and clients[ex][0] == tenant)
        artifacts[art] = (tenant, work, dispatch)
    require(len({v[2] for v in artifacts.values()}) == len(artifacts))

    sessions, opened, pending, requests, claims = {}, set(), {}, defaultdict(list), {}
    closed, usages = Counter(), Counter()
    task_ids, usage_rids = set(), set()
    for i, fields in records:
        _, level, rid, endpoint, logger, thread, msg = fields
        msg = msg.strip()
        if rid:
            requests[rid].append((i, fields))
        if level == 'WARN' and logger == 'DispatchAiUsageService':
            require(rid and rid not in usage_rids)
            usage_rids.add(rid)
        if level == 'WARN' and logger == 'ExecutorUpdateService':
            require(scene in UPGRADES and proof['refusal']['executorId'] in clients)
            task = refusal(stdout[i-1], proof['refusal'])
            require(task not in task_ids)
            task_ids.add(task)
            claims[i] = 'expected_version_refusal/'+task
        if logger not in ('SessionRegistry', 'ExecutorWsEndpoint') or rid or endpoint:
            continue
        found = re.search(r'executorId=([1-9][0-9]*)\b', msg)
        if not found or int(found[1]) not in clients:
            continue
        ex = int(found[1])
        tenant, agent = clients[ex]
        if logger == 'SessionRegistry' and level == 'INFO':
            event = re.fullmatch(rf'session (register|removed) executorId={ex} sessionId=({UUID})', msg)
            if event and event[1] == 'register':
                require(ex not in sessions and event[2] not in opened, 'overlapping or replayed session')
                sessions[ex] = [event[2], 'registered']
                opened.add(event[2])
            elif event:
                require(ex in sessions and sessions[ex][0] == event[2] and sessions[ex][1] == 'connected')
                if ex in pending:
                    require(thread == pending[ex][1])
                sessions[ex][1] = 'removed'
            elif msg.startswith('session replaced '):
                raise ValueError('ambiguous session replacement')
        if logger != 'ExecutorWsEndpoint':
            continue
        if level == 'INFO' and msg.startswith('executor connected '):
            require(msg.startswith(f'executor connected executorId={ex} agentId={agent} tenantId={tenant} '))
            require(ex in sessions and sessions[ex][1] == 'registered')
            sessions[ex][1] = 'connected'
        elif level == 'WARN' and msg == f'WS error executorId={ex} java.io.EOFException':
            require(ex in sessions and sessions[ex][1] == 'connected' and ex not in pending)
            require(i < len(stdout) and stdout[i].lstrip().startswith('at org.apache.tomcat.util.net.NioEndpoint$NioSocketWrapper.fillReadBuffer('))
            pending[ex] = (i, thread)
        elif level == 'INFO' and msg == f'executor disconnected executorId={ex}':
            require(ex in sessions and sessions[ex][1] == 'removed')
            session_id = sessions.pop(ex)[0]
            if ex in pending:
                pos, owner = pending.pop(ex)
                require(thread and thread == owner)
                closed[ex] += 1
                claims[pos] = f'owned_eof/{ex}/{session_id}'
    require(not sessions and not pending, 'incomplete shutdown')
    require(len(task_ids) == (2 if scene in UPGRADES else 0))
    for rid in usage_rids:
        pos, artifact = upload(rid, requests[rid], artifacts)
        usages[artifact] += 1
        claims[pos] = f'optional_empty_usage/{artifact}'
    require(set(usages) == set(artifacts))
    require((sorted(closed.values()), sorted(usages.values())) == PROFILES[scene],
            'unreviewed lifecycle or upload count for '+scene)
    return claims


def match(proofs, stdout, rolling):
    by_scene = defaultdict(list)
    windows = sorted(proofs, key=lambda item: item['started'])
    previous = 0
    for p in windows:
        start, end = p['started'], p['finished']
        require(previous <= start < end and end-start <= 3600)
        previous = end
    for i, line in enumerate(stdout, 1):
        fields = line.split('|', 6)
        if len(fields) != 7 or not re.fullmatch(r'\d{4}-\d\d-\d\d \d\d:\d\d:\d\d,\d{3}', fields[0]):
            continue
        instant = epoch(fields[0])
        for p in windows:
            if p['started'] <= instant <= p['finished']:
                by_scene[p['scene']].append((i, fields))
                break

    claims, mirrors, seen = {}, {}, set()
    for proof in windows:
        scene = proof['scene']
        require(scene not in seen)
        seen.add(scene)
        for pos, reason in scene_claims(proof, by_scene[scene], stdout).items():
            raw = stdout[pos-1]
            require(raw not in mirrors)
            claims['stdout', pos] = mirrors[raw] = scene+'/'+reason
    copied = set()
    for pos, line in enumerate(rolling, 1):
        if line in mirrors:
            require(line not in copied, 'duplicate rolling log record')
            copied.add(line)
            claims['file', pos] = mirrors[line]
    return claims


def controls(proof, claims, stdout):
    """Only the last session may use terminal cleanup. Reconnects need a cause."""
    scene = proof['scene']
    expected, reconnects, witnesses = {}, Counter(), set()
    start, end = proof['started'], proof['finished']
    request_ids = set()
    for (source, line), reason in claims.items():
        if source == 'stdout' and reason.startswith(scene+'/owned_eof/'):
            _, _, executor, session = reason.split('/')
            require(session not in expected)
            expected[session] = (int(executor), line, epoch(stdout[line-1].split('|', 1)[0]))
    require(expected)
    for event in proof['controls']:
        session = event['sessionId']
        require(session in expected, 'extra or reused control')
        ex, pos, timestamp = expected.pop(session)
        require(event['executorId'] == ex and number(event['executorId']))
        witness = event['witnessSha256']
        require(DIGEST.fullmatch(witness) and witness not in witnesses)
        witnesses.add(witness)
        require(start <= event['start'] <= timestamp <= event['end'] <= end)
        kind = event['kind']
        connected = f'|executor connected executorId={ex} '
        current = next((i for i in range(pos-2, -1, -1) if connected in stdout[i]
                        and '|INFO|||ExecutorWsEndpoint|' in stdout[i]), None)
        require(current is not None and epoch(stdout[current][:23]) >= start)
        next_session = next((line for line in stdout[pos:] if connected in line
                             and '|INFO|||ExecutorWsEndpoint|' in line and epoch(line[:23]) <= end), None)
        if next_session:
            reconnects[kind] += 1
        if kind == 'restart':
            rid = event['requestId']
            require(next_session and re.fullmatch(UUID, rid) and event['status'] == 200)
            require(rid not in request_ids)
            request_ids.add(rid)
            path = f'/api/executors/{ex}/restart'
            marker = f'|INFO|{rid}|POST {path}|BizLoggerFilter|'
            require(sum(marker in row and f'|Response finished requestPath={path} status=200 ' in row
                        and event['start'] <= epoch(row[:23]) <= timestamp
                        for row in stdout[current+1:pos-1]) == 1)
        elif kind == 'recovery':
            require(next_session and event['replayVerified'] is True)
        elif kind == 'upgrade':
            require(next_session and 'upgrade' in scene and event['versionVerified'] is True)
        elif kind == 'fixture-switch':
            require(next_session and event['stopped'] is True)
            if scene == 'conversation.usage-persistence':
                require('hostname=native-usage-replay-fixture' in next_session)
        elif kind == 'container-stop':
            require(not next_session and re.fullmatch('[a-f0-9]{64}', event['containerId']))
            require(event['end']-event['start'] <= 30)
            require(stdout[current].rstrip().endswith(' hostname='+event['containerId'][:12]))
        else:
            require(not next_session and kind == 'process-stop' and event['stopped'] is True)
            require(event['cleanupVerified'] is True and event['end']-event['start'] <= 60)
    require(not expected, 'no driver evidence for session')
    planned = {
        'conversation.answer-delivery': {'recovery': 1},
        'runtime.trace-backpressure-final-answer': {'recovery': 1},
        'runtime.trace-usage-fallback': {'fixture-switch': 1},
        'conversation.usage-persistence': {'fixture-switch': 1},
        'managed.conversation-answer-delivery': {'restart': 1, 'recovery': 1},
        'managed.trace-backpressure-final-answer': {'restart': 1, 'recovery': 1},
        'managed.conversation-usage-persistence': {'recovery': 1},
        'managed.log-retention': {'restart': 2},
        'managed.log-rotation': {'restart': 8},
        'executor.upgrade-capability': {'upgrade': 8},
        'legacy.executor-upgrade-capability': {'upgrade': 8},
        'executor.compatibility-upgrade': {'upgrade': 4},
        'legacy.executor-compatibility-upgrade': {'upgrade': 4},
        'managed.busy-upgrade': {'upgrade': 1},
        'managed.compatibility-upgrade': {'upgrade': 1},
        'managed.upgrade-capability': {'upgrade': 1},
    }
    require(dict(reconnects) == planned.get(scene, {}), 'unplanned reconnect for '+scene)


def validate(state, app_log, file_log, stdout, rolling, safe_io):
    state = Path(state)
    root = state / 'scene-proofs'
    if not os.path.lexists(root):
        return {}
    state = safe_io.entry(state)
    root = state / "scene-proofs"
    safe_io.safe(root, directory=True, mode=0o700)
    ctx_bytes = safe_io.raw(state/'runtime.json', mode=None)
    ctx = safe_io.parse(ctx_bytes)
    head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
    require(ctx['git']['commit'] == head and ctx['git']['dirty'] is False and ctx['mode'] == 'image')
    require(not subprocess.check_output(['git', 'status', '--porcelain', '--untracked-files=no']))
    require(Path(ctx['projectRoot']).resolve() == Path.cwd().resolve())
    require(ctx['runId'] == state.name and re.fullmatch('aw-e2e-'+head[:10]+'-[a-f0-9]{8}', state.name))
    for key, path in [('springBootConsole', app_log), ('springBootFile', file_log)]:
        require(safe_io.entry(ctx['logs'][key]) == safe_io.entry(path))
        require(safe_io.entry(path).parent == state/'logs')
    require(not os.path.samefile(app_log, file_log))
    index = safe_io.parse(safe_io.raw(root/'index.json'))
    require(type(index['schema']) is int and index['schema'] == 1 and index['runtimeSha256'] == digest(ctx_bytes))
    require(index['source'] == SOURCE and index['runId'] == state.name)
    require(0 < len(index['scenes']) <= len(PROFILES))
    proofs = []
    owned = set()
    expected_files = {'index.json'}
    for scene, hashes in index['scenes'].items():
        require(scene in PROFILES)
        contents = []
        for kind in ('proof', 'result'):
            name = scene+'.'+kind+'.json'
            expected_files.add(name)
            data = safe_io.raw(root/name)
            require(digest(data) == hashes[kind])
            contents.append(safe_io.parse(data))
        proof, result = contents
        require(proof['scene'] == scene)
        check_result(result, proof, state.name, head, digest(ctx_bytes))
        require(not PROFILES[scene][1] or result.get('realModel') is False)
        executors = {x[0] for x in proof['executors']}
        require(executors and owned.isdisjoint(executors))
        owned.update(executors)
        proofs.append(proof)
    require({p.name for p in root.iterdir()} == expected_files)
    claims = match(proofs, stdout, rolling)
    for proof in proofs:
        controls(proof, claims, stdout)
    return claims
