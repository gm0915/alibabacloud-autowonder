"""Negative controls for owned scenario diagnostics."""
import importlib.util
from pathlib import Path
import unittest

SPEC = importlib.util.spec_from_file_location("scene_diagnostics", Path(__file__).resolve().parents[1] / "lib/scene_diagnostics.py")
diag = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(diag)

RID = '7adae162-b2b0-41d0-8226-46fb3355846b'
SESSION = '87d97cc8-771a-46c0-87ee-dc49b3ad6f5b'
EX = 1797710711297919
PRE = "2026-12-19 21:04:44,734|"
ENDPOINT = 'POST /api/daemon/dispatches/12/artifacts'
WS = PRE + 'INFO|||ExecutorWsEndpoint|worker|'
REG = PRE + 'INFO|||SessionRegistry|worker|'
EOF = PRE + f'WARN|||ExecutorWsEndpoint|worker|WS error executorId={EX} java.io.EOFException'
LINES = [
    REG + f'session register executorId={EX} sessionId={SESSION}',
    WS + f'executor connected executorId={EX} agentId=33 tenantId=22 capacity=1 ip=test hostname=client',
    EOF,
    '\tat org.apache.tomcat.util.net.NioEndpoint$NioSocketWrapper.fillReadBuffer(NioEndpoint.java:123)',
    REG + f'session removed executorId={EX} sessionId={SESSION}',
    WS + f'executor disconnected executorId={EX}',
]
def receipt():
    return dict(scene='conversation.actor-permissions', started=1797714284.0, finished=1797714285.0,
                executors=[[EX, 22, 33]], artifacts=[], refusal=None)

class SceneProofTest(unittest.TestCase):
    def verify(self, rows=LINES, proof=None, mirror=None):
        return diag.match([proof or receipt()], rows, mirror or [])

    def reject(self, rows=LINES, proof=None, mirror=None):
        try:
            result = self.verify(rows, proof, mirror)
        except ValueError:
            return
        self.assertEqual(result, {})

    def test_exact_session_and_rotated_copy(self):
        claims = self.verify(mirror=LINES[2:])
        self.assertEqual(set(claims), {('stdout', 3), ('file', 1)})

    def test_unowned_replayed_or_unfinished_is_never_cleanup(self):
        for key, value in [('started',1797714284.9), ('finished',1797714284.1),
                           ('executors',[[EX,21,33]]), ('executors',[[True,22,33]]),
                           ('executors',[[EX,22,32]]), ('executors',[]),
                           ('scene','other'), ('scene','managed.bindings')]:
            with self.subTest(key=key, value=value):
                self.reject(proof=dict(receipt(), **{key:value}))
        self.reject(LINES + LINES)
        self.reject(mirror=[EOF,EOF])
        for idx in range(len(LINES)):
            self.reject(LINES[:idx]+LINES[idx+1:])

    def test_wrong_thread_status_or_message(self):
        for i, old, new in [(2,'WARN','ERROR'),(2,'|||','|rid||'),(2,'Endpoint','Else'),
                            (2,'EOFException','IOException'),(2,'EOFException','EOFException more'),
                            (4,SESSION,RID),(5,'worker','other')]:
            lines = LINES.copy()
            lines[i] = lines[i].replace(old,new)
            self.reject(lines)

    def test_empty_usage_requires_exact_bytes_success_and_dispatch(self):
        p = dict(receipt(), scene='failure-history.multi-round', artifacts=[[44,22,11,12,EX]])
        rows = list(LINES)
        for rid in [RID, SESSION]:
            def row(logger, msg, level='INFO'):
                return f'{PRE}{level}|{rid}|{ENDPOINT}|{logger}|worker|{msg}'
            rows += [
                row('DaemonArtifactController', 'artifact upload request dispatchId=12 fileCount=1'),
                row('DaemonUploadAuthenticator', 'upload auth ok dispatchId=12 tenantId=22 workitemId=11'),
                row('DaemonArtifactController', 'artifact uploaded dispatchId=12 path=observability/usage.json type=TELEMETRY size=18'),
                row('DispatchAiUsageService', 'usage artifact ingest skipped artifactId=44 ossRef=bucket/t/22/workitem/11/dispatch/12/objects/sha256/'+diag.EMPTY+'/observability/usage.json workitemId=11 dispatchId=12 reason=no_entries','WARN'),
                row('DaemonArtifactController', 'artifact upload receipt prepared dispatchId=12 receiptCount=1 acceptedCount=1 rejectedCount=0 bodyType=Map'),
                row('BizLoggerFilter', f'artifact upload http completed requestPath=/api/daemon/dispatches/12/artifacts requestId={rid} status=200 contentType=application/json contentEncoding=null streamBytes=648 firstNonWhitespaceByte=123 writerUsed=false containerResponse=false committed=true asyncStarted=false exceptionType=none elapsedMs=7'),
                row('BizLoggerFilter', 'Response finished requestPath=/api/daemon/dispatches/12/artifacts status=200 elapsedMs=7')]
        self.assertEqual(len(self.verify(rows,p)),3)
        trace = [s.replace('fileCount=1','fileCount=2').replace('Count=1','Count=2') for s in rows]
        for offset in (13,6):
            trace[offset+4:offset+4] = [trace[offset+2].replace('usage.json','trace.json'), trace[offset+1]]
        self.assertEqual(len(self.verify(trace,p)),3)
        self.reject(trace[:10]+trace[11:],p)
        self.reject(rows[:10]+[rows[7]]+rows[10:],p)
        self.reject(rows[:11]+rows[12:],p)
        for old, new in [('exceptionType=none','exceptionType=IOException'), (diag.EMPTY,'0'*64), ('size=18','size=17'), ('status=200','status=500'),
                         ('acceptedCount=1','acceptedCount=0'), ('no_entries','empty_content'),
                         ('workitemId=11','workitemId=12'), ('|WARN|','|ERROR|'), (RID,SESSION)]:
            self.reject([s.replace(old,new) for s in rows],p)
        self.reject(rows,dict(p,artifacts=[[44,22,11,12,EX+1]]))

    def test_refusal_requires_exact_test_task(self):
        event = PRE + f'WARN|||ExecutorUpdateService|worker|executor upgrade gave up executorId={EX} requestId={RID} reason=unsupported target version "dev"'
        proof = dict(executorId=EX, startedAt=1797714284.1, finishedAt=1797714284.9,
                     cases=[dict(requestId=SESSION,reason='unsupported target version ""'),
                            dict(requestId=RID,reason='unsupported target version "dev"')])
        self.assertEqual(diag.refusal(event,proof),RID)
        for old,new in [(RID,SESSION), ('dev','beta'), ('WARN','ERROR'), (str(EX),'99')]:
            with self.assertRaises(ValueError):
                diag.refusal(event.replace(old,new),proof)

    def test_stale_or_incomplete_proof(self):
        result=dict(realModel=False,scene='conversation.actor-permissions',runId='sample',candidate='a'*40,source=diag.SOURCE,
                    verdict='PASS',exitCode=0,cleanup={'failures':[]},started=1797714284.0,seconds=1,
                    runtimeManifest='f'*64,sha256='c'*64)
        diag.check_result(result,receipt(),'sample','a'*40,'f'*64)
        for key, value in [('runId','older'), ('candidate','0'*40), ('verdict','FAIL'),('exitCode',False),
                           ('exitCode',1), ('cleanup',{'failures':[1]}), ('runtimeManifest','b'*64),('source','b'*40),('ready',False),('platform','a'*40),('realModel',True)]:
            with self.assertRaises(ValueError):
                diag.check_result(dict(result,**{key:value}),receipt(),'sample','a'*40,'f'*64)

    def test_terminal_control_cannot_cover_a_reconnect(self):
        event = dict(sessionId=SESSION, executorId=EX, witnessSha256='a'*64,
                     start=1797714284.1, end=1797714284.95, kind='process-stop',
                     stopped=True, cleanupVerified=True)
        proof = dict(receipt(), controls=[event])
        diag.controls(proof, self.verify(), LINES)
        for changes in [dict(executorId=12), dict(stopped=False), dict(kind='recovery'),
                        dict(sessionId=RID),dict(cleanupVerified=False),dict(end=1797714284.5)]:
            with self.assertRaises(ValueError):
                diag.controls(dict(proof, controls=[dict(event,**changes)]), self.verify(), LINES)
        with self.assertRaises(ValueError):
            diag.controls(proof, self.verify(), LINES+[LINES[1]])
        with self.assertRaises(ValueError):
            diag.controls(dict(proof, controls=[event,event]), self.verify(), LINES)

    def test_native_path_requires_bound_input_and_reviewed_witness(self):
        import json
        import tempfile
        from unittest.mock import patch
        spec = importlib.util.spec_from_file_location("io_proof", SPEC.origin.replace(
            "scene_diagnostics.py", "supplement_cleanup_evidence.py"))
        io = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(io)

        def write(path, value):
            data = json.dumps(value).encode()
            path.write_bytes(data)
            path.chmod(0o600)
            return diag.digest(data)

        with tempfile.TemporaryDirectory() as temp:
            state = Path(temp).resolve()/'aw-e2e-aaaaaaaaaa-bbbbbbbb'
            root = state/'scene-proofs'
            root.mkdir(mode=0o700,parents=True)
            (state/'logs').mkdir()
            a,b = state/'logs/app.log', state/'logs/file.log'
            a.write_text('\\n'.join(LINES))
            b.touch()
            head = 'a'*40
            rt = write(state/'runtime.json',dict(git=dict(commit=head,dirty=False),
                runId=state.name, projectRoot=str(Path.cwd()), mode='image',
                logs=dict(springBootConsole=str(a),springBootFile=str(b))))
            proof = receipt()
            name = proof['scene']
            proof['controls'] = [dict(sessionId=SESSION, executorId=EX, witnessSha256='a'*64,
                start=1797714284.1, end=1797714284.95, kind='process-stop', stopped=True, cleanupVerified=True)]
            result = dict(scene=name,runId=state.name,candidate=head,source=diag.SOURCE,
                verdict='PASS',exitCode=0,cleanup={'failures':[]},started=proof['started'],seconds=1,
                runtimeManifest=rt,sha256='c'*64,realModel=False)
            hashes = dict(proof=write(root/(name+'.proof.json'),proof),
                          result=write(root/(name+'.result.json'),result))
            index = dict(schema=1,runtimeSha256=rt,source=diag.SOURCE,runId=state.name,scenes={name:hashes})
            write(root/'index.json',index)

            def scan():
                with patch.object(diag.subprocess,'check_output',side_effect=[head,'']):
                    return diag.validate(state,a,b,LINES,[],io)
            self.assertEqual(set(scan()),{('stdout',3)})
            (root/'unexpected').touch()
            with self.assertRaises(ValueError):
                scan()
            (root/'unexpected').unlink()
            proof['controls'] = []
            path = root/(name+'.proof.json')
            replacement = write(path,proof)
            with self.assertRaises(ValueError):
                scan()
            hashes['proof'] = replacement
            write(root/'index.json',index)
            with self.assertRaises(ValueError):
                scan()
            path.unlink()
            path.symlink_to(root/'index.json')
            with self.assertRaises(ValueError):
                scan()

    def test_restarts_consume_current_session_response_once(self):
        id2, id3 = '2'*8+SESSION[8:], '3'*8+SESSION[8:]
        path = f'/api/executors/{EX}/restart'
        def cycle(sid, rid):
            msg = PRE+f'INFO|{rid}|POST {path}|BizLoggerFilter|worker|Response finished requestPath={path} status=200 elapsedMs=7'
            lines = [s.replace(SESSION,sid) for s in LINES]
            return lines[:2]+[msg]+lines[2:]
        a, b = cycle(SESSION, RID), cycle(id2, id3)
        final = [s.replace(SESSION,id3) for s in LINES]
        def action(session, rid):
            return dict(sessionId=session, executorId=EX, start=1797714284.1, end=1797714284.95,
                        witnessSha256=diag.digest(session.encode()), kind='restart', status=200, requestId=rid)
        proof = dict(receipt(), scene='managed.log-retention',controls=[action(SESSION,RID),action(id2,id3)])
        claims = {('stdout',4):f'managed.log-retention/owned_eof/{EX}/{SESSION}',
                  ('stdout',11):f'managed.log-retention/owned_eof/{EX}/{id2}'}
        diag.controls(proof,claims,a+b+final)
        with self.assertRaises(ValueError):
            diag.controls(proof,claims,a[:2]+[b[2]]+a[3:]+[a[2]]+b[:2]+b[3:]+final)
        with self.assertRaises(ValueError):
            diag.controls(dict(proof,controls=[action(SESSION,RID),action(id2,RID)]),claims,a+b+final)

    def test_earlier_container_is_not_current(self):
        event = dict(sessionId=SESSION, executorId=EX, witnessSha256='a'*64,
                     start=1797714284.1, end=1797714284.95, kind='container-stop', containerId='a'*64)
        old = LINES[1].replace('hostname=client','hostname='+'a'*12)
        proof = dict(receipt(), controls=[event])
        claims = {('stdout',4):f'conversation.actor-permissions/owned_eof/{EX}/{SESSION}'}
        diag.controls(proof,claims,[old,LINES[0],old]+LINES[2:])
        with self.assertRaises(ValueError):
            diag.controls(proof,claims,[old]+LINES)
