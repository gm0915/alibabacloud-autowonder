"""Cross-check offline scene receipts against the *active* Community lifecycle.

The reviewed local runner is trusted for its signed-off scenario results, observed
DB ownership, and process/control receipts. No matching by severity, wall-clock
overlap, or message alone. Only exact copies of proven stdout rows may be joined
in the rolling appender. Nothing here creates an HTTP request ID.
"""
from collections import Counter, defaultdict
from datetime import datetime, timezone
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess

SOURCE = 'ed86296ffdce0b913c3e4a57560ed50419644569'
SOURCE_152 = '2b81722e1fce8161a4204b697c64d5c5ddf3388e'
QCA = 'runtime.qca-binding-contract'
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

# The two reviewed inputs share the original counts. The additional QCA
# contract belongs only to 1.5.2. No source inference from individual rows.
PROFILES_152 = {**PROFILES, QCA: ([1, 1], [])}
BY_SOURCE = {SOURCE: PROFILES, SOURCE_152: PROFILES_152}


def require(condition, why='invalid scene evidence'):
    if not condition:
        raise ValueError(why)


def number(value):
    return type(value) is int and 0 < value < 2**64


def epoch(value):
    return datetime.strptime(value, '%Y-%m-%d %H:%M:%S,%f').replace(tzinfo=timezone.utc).timestamp()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False).encode()


def qca_witness(qca, event):
    """One executor/session and its termination, joined to the same native cleanup."""
    return dict(schema=1, control={key: event[key] for key in (
        'scene', 'sessionId', 'executorId', 'kind', 'containerId', 'start', 'end')},
        evidenceSha256=digest(canonical(qca)))


def qca_window(qca):
    begin, end = qca['requestedAt'], qca['cleanedAt']
    require(all(type(x) in (int, float) and 0 < x < 2**64 for x in (begin, end)))
    require(0 < end-begin <= 30)
    return math.floor(begin*1000)/1000, math.ceil(end*1000)/1000


def receipt_document(text, expected):
    def unique(pairs):
        result = dict(pairs)
        require(len(result) == len(pairs))
        return result
    require(digest(text.encode()) == expected)
    return json.loads(text, object_pairs_hook=unique)


def check_qca(result, proof):
    # The external runner verifies the private business reports, original
    # native facts and review bundle before projecting these safe receipts.
    qca = proof['qca']
    attempt = result['attempt']
    require(re.fullmatch(r'[0-9]{8}T[0-9]{6}-[0-9a-f]{10}', attempt))
    require(result['phase'] == 'SCENARIO' and result['logGate'] == 'PENDING')
    require(result['verdict'] == 'REVIEW_REQUIRED' and 'reviewReason' not in result)
    preflight = result['modelPreflight']
    require(preflight['cli'] == '/usr/local/bin/qodercli' and preflight['authMode'] == 'personal-access-token')
    require(re.fullmatch(r'[0-9]+(?:\.[0-9]+){2}', preflight['version']))
    require(all(DIGEST.fullmatch(result[key]) for key in (
        'wrapper', 'script', 'catalog', 'adapter', 'layer', 'manifestSha256', 'startupSha256', 'artifactSha256')))
    hashes = result['digests']
    require(set(hashes) == {'evidence/review-bundle.json', 'evidence/worker-result.json',
            'evidence/progress.log', QCA+'/initial.json', QCA+'/recovery.json',
            QCA+'/result.json', QCA+'/automatic-cleanup.json', QCA+'/expected-rejections.jsonl'})
    require(len(set(hashes.values())) == len(hashes) and all(DIGEST.fullmatch(h) for h in hashes.values()))
    require(hashes['evidence/review-bundle.json'] == result['reviewSha256'])
    worker = receipt_document(qca['worker'], hashes['evidence/worker-result.json'])
    require(canonical(worker) == canonical(dict(scene=QCA, verdict='REVIEW_REQUIRED', exitCode=0)))

    review, outcome = qca['decisions'], qca['reviewed']
    require(review['attempt'] == outcome['attempt'] == attempt)
    require(type(review['reviewer']) is str and review['reviewer'].strip()
            and review['reviewer'] == outcome['reviewer'])
    require(outcome['scope'] == 'single' and outcome['verdict'] == 'PASS')
    decision, = review['decisions']
    reason = decision['reason']
    require(type(reason) is str and reason.strip() and decision['scene'] == QCA)
    require(decision['verdict'] == 'PASS' and decision['evidenceSha256'] == result['reviewSha256'])
    require(canonical(outcome['results']) == canonical([dict(result, verdict='PASS', reviewReason=reason)]))

    cleanup = receipt_document(qca['cleanup'], hashes[QCA+'/automatic-cleanup.json'])
    require(cleanup['scene'] == QCA and cleanup['verdict'] == 'REVIEW_REQUIRED')
    require(all(cleanup[k] is True for k in ('nativeCleanup', 'platformCleanup', 'conversationVaultVerified')))
    require(cleanup['nativeDiagnostics'] == [] and re.fullmatch(NUMBER, cleanup['runtimeInstanceId']))
    clients = proof['executors']
    require(len(clients) == 2 and len({x[2] for x in clients}) == 2)
    require({str(x[1]) for x in clients} == {cleanup['workspaceId']})
    require(cleanup['executorId'] in {str(x[0]) for x in clients})
    cloud = cleanup['cloudCleanup']
    require(type(cloud['bindingCount']) is int and cloud['bindingCount'] == 2)
    require(cloud['foreignResourcesPreserved'] is True)
    require(all(number(cloud['removed'][k]) for k in ('sessions', 'files', 'vaults', 'environments', 'agents')))
    reports = cleanup['nativeEvidence']
    require([r['phase'] for r in reports] == ['prepare', 'install', 'cleanup'])
    for i, row in enumerate(reports, 1):
        suffix = f"/{result['runId']}/{attempt}/{QCA}/0{i}-{row['phase']}/result.json"
        require(row['report'].endswith(suffix))
    refs = [r['sha256'] for r in reports] + [qca[k] for k in (
        'requestSha256', 'installFactsSha256', 'cleanupFactsSha256')]
    require(len(set(refs)) == len(refs) and all(DIGEST.fullmatch(h) for h in refs))
    require(DIGEST.fullmatch(qca['containerId']))
    start, end = qca_window(qca)
    require(proof['started'] <= start < end <= proof['finished'])


TRACE = 'runtime.trace-backpressure-final-answer'
MANAGED_TRACE = 'managed.trace-backpressure-final-answer'
IDLE = 'legacy.executor-upgrade-capability'
TRACE_REPORT = 'trace-backpressure-result.json'
DECLARATION = 'diagnostic-expectations.json'
BUSY_REPORT = 'upgrade-capability/busy-reconnect/busy-reconnect-result.json'
SUMMARY = 'upgrade-capability/upgrade-summary.json'
FAULT_FILES = {
    TRACE: (TRACE_REPORT, DECLARATION),
    MANAGED_TRACE: (TRACE_REPORT, 'normal-result.json'),
    IDLE: (BUSY_REPORT, SUMMARY, 'upgrade-capability/'+DECLARATION),
}


def trace_replay(report, declaration):
    """A 1013 close precedes the deliberate loss of an accepted result ACK."""
    pressure = report['checks']['pressure']
    final = report['checks']['criticalQuestion']
    transport = report['transport']
    receipt, = declaration
    ex, did, closed = receipt['executorId'], receipt['dispatchId'], receipt['closedAt']
    require(number(ex) and number(did) and type(closed) in (int, float))
    close = dict(generation=1, closeCode=1013, closedAt=closed)
    expected = dict(close, executorId=ex, dispatchId=did, replayAccepted=True, sameResultId=True,
                    replayGeneration=3, pendingResults=0, outcomeCount=1, durableArchiveVerified=True)
    for evidence in (declaration, report['verifiedInboundOverloads'], pressure['verifiedInboundOverloads']):
        require(canonical(evidence) == canonical([expected]))
    require(report['status'] == 'PASS' and pressure['dispatchId'] == did and number(pressure['workitemId']))
    require(pressure['platformStatus'] == 'SUCCEEDED' and pressure['providerCompleted'] is True)
    require(number(pressure['toolEffects']) and pressure['toolEffects'] == 1)
    cleanup = report['cleanup']
    require(cleanup['ownedAPISoftDeletes'] is True and cleanup['errors'] == [])
    emitted, = report['pressureInput']['emitted']
    require(emitted['completedBeforeRelease'] is True and
            emitted['chunks'] == emitted['consumedChunks'] == report['pressureInput']['consumedChunks'] == 1536)
    for stage in (pressure, final):
        wire = stage['transport']
        require(wire['holdSeconds'] >= 11.5 and wire['bytesReadDuringHold'] == 0)
        require(wire['wsErrors'] == wire['wsErrorDetails'] == [])
    require(transport['handshakes'] == 3 and canonical(transport['closedGenerations']) == b'[1,2,3]')
    # The proxy joins both pumps after final delivery. Only an idle read on
    # the already closed descriptor is admissible in that last snapshot.
    if transport['wsErrors'] or transport['wsErrorDetails']:
        detail, = transport['wsErrorDetails']
        late = dict(generation=3, direction='server', reason='WS_IO_ERROR')
        require(transport['wsErrors'] == [late] and detail['relativeSeconds'] > final['transport']['holdFinishedSeconds'])
        require(detail == dict(late, operation='read_frame', errorType='OSError', errno=9,
                               relativeSeconds=detail['relativeSeconds'], partialMessage=False)
                and detail['partialMessage'] is False)
    pre, replay = report['reconnectExpectation'], pressure['reconnect']
    require(pre['dispatchId'] == did and pre['oldGeneration'] == replay['oldGeneration'] == 2)
    require(pre['outboxPending'] is False and replay['generation'] == 3 and replay['resultFrames'] == 2)
    require(replay['acceptedACK'] is replay['sameResultId'] is replay['oldGenerationClosed'] is True)
    require(canonical(replay['pendingResults']) == b'0' and re.fullmatch(UUID, pre['resultId']))
    for wire in (pressure['transport'], final['transport'], transport):
        require(canonical(wire['overloadCloses']) == canonical([close]) and canonical(wire['droppedTaskAcks']) == b'1')
        for key in ('results', 'acks'):
            frames = [v for v in wire[key] if v['dispatchId'] == did or v['resultId'] == pre['resultId']]
            require(all(v['dispatchId'] == did for v in frames))
            require([v['generation'] for v in frames] == [2, 3])
            for v in frames:
                require(v['resultId'] == pre['resultId'] and v['dispatchIdType'] == 'int' and v['resultIdType'] == 'str')
                if key == 'acks':
                    require(v['accepted'] is True and v['disposition'] == 'ACCEPTED')
                    require(v['forwarded'] is (v['generation'] == 3))
                else:
                    require(v['success'] is v['forwarded'] is True)
    archive, ledger = pressure['losslessArchive'], pressure['archivedCanonical']
    require(canonical(archive['durableReceipts']) == b'1' and archive['originalBytes'] == pressure['rawEventsArtifact']['bytes'])
    require(ledger['eventCount'] == ledger['lastSeq'] and number(ledger['lastSeq']))
    require(number(ledger['completedSessions']) and number(ledger['completedTurns']))
    for artifact in (pressure['rawEventsArtifact'], pressure['traceArtifact'], final['persistedFinalReply']):
        require(number(artifact['bytes']) and DIGEST.fullmatch(artifact['sha256']))
    require(final['providerCompleted'] is final['actualDeliveryACK'] is final['duplicateAnswerIdempotent'] is True)
    require(final['deliveryStatus'] == 'WRITTEN' and canonical(final['providerAnswerCount']) == b'1'
            and canonical(final['pendingConversationFrames']) == b'0')
    return ex, did, closed


def check_fault(result, proof, source):
    """Only reports hashed by this exact runner result can extend attribution."""
    scene = proof['scene']
    require(source == SOURCE_152 and scene in FAULT_FILES)
    files = proof['transportFault']
    require(set(files) == {'worker-result.json', *FAULT_FILES[scene]})
    managed = scene == MANAGED_TRACE
    reports = {}
    for name, text in files.items():
        expected = result['digests']['evidence/'+name] if managed else result['receipts'][name]['sha256']
        reports[name] = receipt_document(text, expected)
    require(canonical(reports['worker-result.json']) == canonical(dict(scene=scene, verdict='PASS', exitCode=0)))
    start, end = proof['started'], proof['finished']
    if not managed:
        require(result['execution'] == 'linux/arm64')
    if scene == IDLE:
        idle = reports['upgrade-capability/'+DECLARATION]['idleRestartNotifySendFailures']
        busy, summary = reports[BUSY_REPORT], reports[SUMMARY]
        ex, did = idle['executorId'], busy['dispatchId']
        require(number(ex) and number(did) and idle['dispatchIds'] == [did])
        require(start <= idle['startedAt'] < idle['finishedAt'] <= end)
        require(busy['dispatchStatus'] == 'SUCCEEDED' and busy['restartStatus'] == 'COMPLETED')
        require(re.fullmatch(UUID, busy['requestId']) and busy['oldVersion'] == '0.3.7')
        require(busy['newVersion'] == summary['targetVersion'] != busy['oldVersion']
                and re.fullmatch(r'\d+\.\d+\.\d+', busy['newVersion']))
        for a, b in [('progressBeforeDisconnect', 'progressAfterReconnect'), ('oldStartedAt', 'newStartedAt')]:
            require(DIGEST.fullmatch(busy[a]) and DIGEST.fullmatch(busy[b]) and busy[a] != busy[b])
        diag = summary['runtimeDiagnostics']
        require(summary['verdict'] == diag['verdict'] == 'PASS' and 'busy' in diag['phases'])
        require(summary['cleanup']['confirmed'] is diag['confirmed'] is True and
                summary['cleanup']['errors'] == diag['errors'] == [])
    else:
        report = reports[TRACE_REPORT]
        ex, did, closed = trace_replay(report, reports.get(DECLARATION, report)['verifiedInboundOverloads'])
        require(start < closed < end)
        if managed:
            normal = reports['normal-result.json']
            require(result['appRestarted'] is False and normal['verdict'] == 'PASS')
            require(normal['cleanup'] is normal['platformCleanup'] is True)
            require(normal['business']['traceStatus'] == 'PASS' and str(normal['business']['executorId']) == str(ex))
        else:
            require(report['scenario'] == TRACE and report['cleanup']['daemonStopped'] is report['cleanup']['proxyStopped'] is True)
    owned, = [row for row in proof['artifacts'] if row[3:] == [did, ex]]
    if scene != IDLE:
        require(owned[2] == report['checks']['pressure']['workitemId'])


def check_result(result, proof, run_id, head, runtime_hash, source=SOURCE):
    require(source in BY_SOURCE and proof['scene'] in BY_SOURCE[source])
    require(proof.get('source', source) == proof.get('upstream', source) == source)
    require(('qca' in proof) == (proof['scene'] == QCA))
    require(result['scene'] == proof['scene'] and result['runId'] == run_id)
    require(type(result['exitCode']) is int and result['exitCode'] == 0)
    require(result['started'] == proof['started'])
    scene = proof['scene']
    if 'transportFault' in proof:
        check_fault(result, proof, source)
    if scene == QCA:
        check_qca(result, proof)
    else:
        require(result['verdict'] == 'PASS')
    linux = scene in ('runtime.trace-backpressure-final-answer', 'legacy.executor-compatibility-upgrade',
                      'legacy.executor-upgrade-capability')
    managed = scene.startswith('managed.') or scene in (
        QCA, 'runtime.gc-retention', 'executor.compatibility-upgrade', 'executor.upgrade-capability')
    require(('platform' in result) == managed and ('cleanupConfirmed' in result) == linux)
    require(('cleanup' in result) == (not managed and not linux))
    require(result.get('ready', True) is True and result.get('restored', True) is True)
    require(result.get('runtimeManifest', runtime_hash) == runtime_hash)
    needs_model = scene in {
        QCA,
        'chief.official-capabilities', 'conversation.usage-persistence', 'runtime.real-qoder-delivery',
        'managed.chief-official-capabilities', 'managed.conversation-usage-persistence',
        'managed.busy-upgrade', 'managed.bindings', 'managed.compatibility-upgrade',
        'managed.upgrade-capability', 'managed.real-qoder-delivery', 'executor.compatibility-upgrade',
        'legacy.executor-compatibility-upgrade',
    }
    require(result['realModel'] is needs_model)
    if managed:
        require('source' not in result and result['platform'] == head and result['upstream'] == source)
        if scene == QCA:
            require(result['runtimeManifest'] == runtime_hash)
        require(result['ready'] is True and result['restored'] is True)
        require(DIGEST.fullmatch(result['digests']['evidence/worker-result.json']))
        require(result['finished'] == proof['finished'])
    else:
        require('upstream' not in result and result['candidate'] == head and result['source'] == source)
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


# Reviewed Tomcat/JDK stack from sendCommittedFrame through the socket write.
# A different exception path needs independent review, including continuations.
IDLE_STACK = 'd015fb304be474ee81a07b4a4b3dd85ab34407e9fe2f779f706a88ceb0c3f014'


def fault_stack(lines, pos):
    end = pos
    while end < len(lines) and not re.match(r'^\d{4}-\d\d-\d\d[ T]\d\d:\d\d:\d\d', lines[end]):
        end += 1
    return lines[pos:end]


def fault_claim(proof, records, stdout):
    """Join the controlled fault to its own sessions and exactly one commit."""
    scene = proof['scene']
    candidates = [(i, row) for i, row in records if row[1] in ('WARN', 'ERROR') and
                  ((row[4] == 'InboundFrameScheduler' and row[6].startswith('inbound frame queue full ')) or
                   (row[4] == 'InboundFrameRouter' and row[6].startswith('result ack send failed ')))]
    if not candidates and 'transportFault' not in proof:
        return None
    require(scene in FAULT_FILES and 'transportFault' in proof)
    (pos, warn), = candidates
    require(warn[1:4] == ['WARN', '', ''] and warn[5])
    files = proof['transportFault']
    idle = scene == IDLE
    if idle:
        entry = json.loads(files['upgrade-capability/'+DECLARATION])['idleRestartNotifySendFailures']
        did, = entry['dispatchIds']
    else:
        entry, = json.loads(files[TRACE_REPORT])['verifiedInboundOverloads']
        did = entry['dispatchId']
    ex = entry['executorId']
    stamp = epoch(warn[0])

    def rows(logger, pattern, level='INFO'):
        return [(i, epoch(r[0]), r[5], match) for i, r in records if r[1] == level and not r[2] and not r[3]
                and r[4] == logger and (match := re.fullmatch(pattern, r[6].strip()))]

    def one(logger, pattern):
        row, = rows(logger, pattern)
        return row

    def ordered(*events):
        require(all(a[0] < b[0] and a[1] <= b[1] for a, b in zip(events, events[1:])), 'fault order')

    # Managed restarts the original worker once to insert its proxy. Only
    # the three subsequent sessions belong to the injected transport.
    registered = rows('SessionRegistry', rf'session register executorId={ex} sessionId=({UUID})')
    removed = rows('SessionRegistry', rf'session removed executorId={ex} sessionId=({UUID})')
    connected = rows('ExecutorWsEndpoint', rf'executor connected executorId={ex} .+')
    disconnected = rows('ExecutorWsEndpoint', rf'executor disconnected executorId={ex}')
    count = 4 if scene == MANAGED_TRACE else 3
    require(len(registered) == len(removed) == len(connected) == len(disconnected) == count)
    sessions = [r[3][1] for r in registered]
    require(len(set(sessions)) == count and sessions == [r[3][1] for r in removed])
    ordered(*(r for group in zip(registered, connected, removed, disconnected) for r in group))
    controls_for_ex = [(e['sessionId'], e['kind']) for e in proof['controls'] if e['executorId'] == ex]
    planned = ['upgrade', 'upgrade', 'process-stop'] if idle else ['recovery', 'process-stop']
    if scene == MANAGED_TRACE:
        planned.insert(0, 'restart')
    controlled = sessions if idle else sessions[:-3] + sessions[-2:]
    require(sorted(controls_for_ex) == sorted(zip(controlled, planned)))

    ack = one('InboundFrameRouter', rf'inbound TASK_ACK dispatchId={did} executorId={ex}')
    running = one('DispatchService', rf'dispatch transition dispatchId={did} status=RUNNING version=\d+')
    success = one('DispatchService', rf'dispatch transition dispatchId={did} status=(SUCCEEDED|FAILED|CANCELED|CANCELLED|TIMED_OUT) version=\d+')
    require(success[3][1] == 'SUCCEEDED')
    commit = one('DispatchResultCoordinator', rf'dispatch result committed dispatchId={did} transactionMs=\d+ afterCommitMs=\d+')
    frames = rows('InboundFrameScheduler', rf'inbound frame finished executorId={ex} dispatchId={did} type=TASK_RESULT queueMs=\d+ processingMs=\d+')
    initial, *replays = frames
    require(success[2] == commit[2] == initial[2])
    ordered(connected[-3], ack, running, removed[-3], connected[-2], success, commit, initial,
            connected[-1], *replays, removed[-1])
    event = (pos, stamp)
    if not idle:
        require(warn[4] == 'InboundFrameScheduler' and warn[6].strip() ==
                f'inbound frame queue full executorId={ex} dispatchId={did} type=TASK_PROGRESS; closing session for replay')
        require(not fault_stack(stdout, pos) and len(replays) == 1)
        require(warn[5] == removed[-3][2] == disconnected[-3][2])
        require(stamp <= entry['closedAt'] <= min(stamp+2, disconnected[-3][1]))
        ordered(running, event, removed[-3])
        ordered(initial, removed[-2])
        recovery, = [e for e in proof['controls'] if e['sessionId'] == sessions[-2]]
        require(recovery['start'] == commit[1] and recovery['end'] == connected[-1][1])
        return pos, f'inbound_overload/{ex}/{did}'

    require(warn[4] == 'InboundFrameRouter' and warn[6].strip() ==
            f'result ack send failed dispatchId={did} executorId={ex} java.io.IOException: java.io.IOException: Broken pipe')
    require(digest('\n'.join(fault_stack(stdout, pos)).encode()) == IDLE_STACK)
    require(warn[5] == commit[2] and len(replays) == 2)
    path = f'/api/executors/{ex}/launch-command/apply'
    apply, = [(i, epoch(r[0])) for i, r in records if r[1] == 'INFO' and re.fullmatch(UUID, r[2])
              and r[3:5] == ['POST '+path, 'BizLoggerFilter']
              and re.fullmatch(rf'Response finished requestPath={path} status=200 elapsedMs=\d+', r[6].strip())]
    ordered(ack, apply, removed[-3])
    eof, = [r for r in rows('ExecutorWsEndpoint', rf'WS error executorId={ex} java\.io\.EOFException', 'WARN')
            if connected[-2][0] < r[0] < removed[-2][0]]
    ordered(commit, eof, event, disconnected[-2], initial)
    # Different threads can append the removal before the earlier write error.
    require(stamp <= removed[-2][1] and connected[-2][1] <= entry['startedAt'] <= success[1])
    require(replays[-1][1] <= entry['finishedAt']-1 <= disconnected[-1][1])
    return pos, f'idle_restart_ack/{ex}/{did}'


def scene_claims(proof, records, stdout):
    scene = proof['scene']
    require(scene in PROFILES_152)
    if scene == QCA:
        cleanup_start, cleanup_end = qca_window(proof['qca'])
        timeline = {}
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
        if scene == QCA:
            stamp = epoch(fields[0])
            require(timeline.get(ex, proof['started']) <= stamp <= cleanup_end)
            timeline[ex] = stamp
        if logger == 'SessionRegistry' and level == 'INFO':
            event = re.fullmatch(rf'session (register|removed) executorId={ex} sessionId=({UUID})', msg)
            if event and event[1] == 'register':
                require(ex not in sessions and event[2] not in opened, 'overlapping or replayed session')
                if scene == QCA:
                    require(len(opened) < 2)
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
            if scene == QCA:
                require(stamp <= cleanup_start)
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
    require((sorted(closed.values()), sorted(usages.values())) == PROFILES_152[scene],
            'unreviewed lifecycle or upload count for '+scene)
    fault = fault_claim(proof, records, stdout)
    if fault:
        pos, reason = fault
        claims[pos] = reason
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
    faults = {stdout[i-1]: fault_stack(stdout, i) for (_, i), reason in claims.items()
              if reason.split('/')[1] in ('inbound_overload', 'idle_restart_ack')}
    copied = set()
    for pos, line in enumerate(rolling, 1):
        if line in mirrors:
            require(line not in copied, 'duplicate rolling log record')
            if line in faults:
                require(fault_stack(rolling, pos) == faults[line], 'changed fault continuation')
            copied.add(line)
            claims['file', pos] = mirrors[line]
    require(copied.issuperset(faults), 'missing fault mirror')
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
        if scene == QCA:
            qca = proof['qca']
            require(event['scene'] == scene and kind == 'container-stop')
            require(event['containerId'] == qca['containerId'])
            require((event['start'], event['end']) == qca_window(qca))
            require(digest(canonical(qca_witness(qca, event))) == witness)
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
    source = index['source']
    require(source in BY_SOURCE and index['runId'] == state.name)
    profiles = BY_SOURCE[source]
    require(0 < len(index['scenes']) <= len(profiles))
    proofs = []
    owned = set()
    expected_files = {'index.json'}
    for scene, hashes in index['scenes'].items():
        require(scene in profiles)
        contents = []
        for kind in ('proof', 'result'):
            name = scene+'.'+kind+'.json'
            expected_files.add(name)
            data = safe_io.raw(root/name)
            require(digest(data) == hashes[kind])
            contents.append(safe_io.parse(data))
        proof, result = contents
        require(proof['scene'] == scene)
        check_result(result, proof, state.name, head, digest(ctx_bytes), source)
        require(not profiles[scene][1] or result.get('realModel') is False)
        executors = {x[0] for x in proof['executors']}
        require(executors and owned.isdisjoint(executors))
        owned.update(executors)
        proofs.append(proof)
    require({p.name for p in root.iterdir()} == expected_files)
    claims = match(proofs, stdout, rolling)
    for proof in proofs:
        controls(proof, claims, stdout)
    return claims
