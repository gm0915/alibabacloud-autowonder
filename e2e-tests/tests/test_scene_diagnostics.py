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


class SourceBindingTest(unittest.TestCase):
    source = '2b81722e1fce8161a4204b697c64d5c5ddf3388e'
    qca = 'runtime.qca-binding-contract'

    def test_only_reviewed_source_and_scene_pairs(self):
        self.assertEqual(diag.SOURCE, 'ed86296ffdce0b913c3e4a57560ed50419644569')
        self.assertEqual(diag.SOURCE_152, self.source)
        self.assertNotIn(self.qca, diag.PROFILES)
        self.assertEqual(diag.PROFILES_152, {**diag.PROFILES, self.qca: ([1, 1], [])})
        for scene, managed in [('conversation.actor-permissions', False), ('managed.bindings', True)]:
            proof = dict(receipt(), scene=scene)
            base = dict(scene=scene, runId='run', started=proof['started'], verdict='PASS',
                        realModel=managed, exitCode=0, runtimeManifest='f'*64)
            for source in (diag.SOURCE, self.source):
                if managed:
                    result = dict(base, upstream=source, platform='a'*40, ready=True, restored=True,
                                  finished=proof['finished'], digests={'evidence/worker-result.json': 'b'*64})
                else:
                    result = dict(base, source=source, candidate='a'*40, seconds=1, sha256='c'*64,
                                  cleanup={'failures': []})
                for index in (diag.SOURCE, self.source, 'e'*40):
                    args = result, proof, 'run', 'a'*40, 'f'*64, index
                    if source == index:
                        diag.check_result(*args)
                    else:
                        with self.assertRaises(ValueError):
                            diag.check_result(*args)
                mixed = dict(result, **({'source': source} if managed else {'upstream': source}))
                with self.assertRaises(ValueError):
                    diag.check_result(mixed, proof, 'run', 'a'*40, 'f'*64, source)


class QcaSceneTest(unittest.TestCase):
    def setUp(self):
        import json
        import tempfile
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.state = Path(self.temp.name).resolve()/'aw-e2e-aaaaaaaaaa-1234abcd'
        self.root = self.state/'scene-proofs'
        self.root.mkdir(mode=0o700, parents=True)
        (self.state/'logs').mkdir()
        self.console, self.file = [self.state/'logs'/name for name in ('out', 'app')]
        self.head = 'a'*40
        self.source = SourceBindingTest.source
        scene = SourceBindingTest.qca
        rt = self.write(self.state/'runtime.json', dict(
            git=dict(commit=self.head, dirty=False), runId=self.state.name, mode='image',
            projectRoot=str(Path.cwd()), logs=dict(springBootConsole=str(self.console), springBootFile=str(self.file))))
        p = receipt()
        self.proof = dict(p, scene=scene, executors=p['executors']+[[EX+1,22,34]], controls=[])
        cid = '1'*64
        attempt = '20270122T010203-1234567890'
        self.lines = []
        for i, session in enumerate([SESSION, RID]):
            self.proof['controls'].append(dict(scene=scene, executorId=EX+i, sessionId=session,
                kind='container-stop', containerId=cid, start=p['started']+.4, end=p['started']+.9))
            for n, line in enumerate(LINES):
                self.lines.append(line.replace(SESSION, session).replace(str(EX), str(EX+i))
                                  .replace('agentId=33', 'agentId='+str(33+i)).replace('client', cid[:12])
                                  .replace(',734', ',200' if n < 2 else ',734'))
        self.cleanup = dict(scene=scene, verdict='REVIEW_REQUIRED', executorId=str(EX), workspaceId='22',
            runtimeInstanceId='42', nativeCleanup=True, platformCleanup=True, conversationVaultVerified=True,
            nativeDiagnostics=[], nativeEvidence=[dict(phase=k, sha256=diag.digest(k.encode()),
                report=f'/tmp/{self.state.name}/{attempt}/{scene}/0{i}-{k}/result.json')
                for i,k in enumerate(('prepare','install','cleanup'),1)],
            cloudCleanup=dict(bindingCount=2, foreignResourcesPreserved=True,
                              removed=dict(sessions=1, files=2, vaults=1, environments=1, agents=1)))
        worker = json.dumps(dict(scene=scene, verdict='REVIEW_REQUIRED', exitCode=0))
        hashes = {k:diag.digest(k.encode()) for k in ['evidence/review-bundle.json','evidence/progress.log',
                  scene+'/result.json',scene+'/initial.json',scene+'/recovery.json',scene+'/expected-rejections.jsonl']}
        hashes['evidence/worker-result.json'] = diag.digest(worker.encode())
        self.raw = dict(scene=scene, attempt=attempt, runId=self.state.name, platform=self.head,
            upstream=self.source, started=p['started'], finished=p['finished'], ready=True, restored=True,
            realModel=True, phase='SCENARIO', verdict='REVIEW_REQUIRED', exitCode=0, logGate='PENDING',
            runtimeManifest=rt, reviewSha256=hashes['evidence/review-bundle.json'], digests=hashes)
        for key in ('wrapper','script','catalog','adapter','layer','manifestSha256','startupSha256','artifactSha256'):
            self.raw[key] = diag.digest(key.encode())
        self.raw['modelPreflight'] = dict(cli='/usr/local/bin/qodercli', authMode='personal-access-token', version='1.0.0')
        decision = dict(scene=scene, verdict='PASS', reason='two turns verified', evidenceSha256=self.raw['reviewSha256'])
        self.qca = self.proof['qca'] = dict(worker=worker, containerId=cid, requestedAt=p['started']+.4002,
            cleanedAt=p['started']+.8991, requestSha256='2'*64, installFactsSha256='3'*64, cleanupFactsSha256='4'*64,
            decisions=dict(attempt=attempt, reviewer='reviewer', decisions=[decision]),
            reviewed=dict(attempt=attempt, scope='single', reviewer='reviewer', verdict='PASS'))
        self.seal()

    @staticmethod
    def write(path, value):
        import json
        data = json.dumps(value).encode()
        path.write_bytes(data)
        path.chmod(0o600)
        return diag.digest(data)

    def seal(self):
        import json
        self.qca['cleanup'] = json.dumps(self.cleanup)
        self.raw['digests'][self.raw['scene']+'/automatic-cleanup.json'] = diag.digest(self.qca['cleanup'].encode())
        self.qca['reviewed']['results'] = [dict(self.raw, verdict='PASS', reviewReason='two turns verified')]
        for event in self.proof['controls']:
            blob = json.dumps(diag.qca_witness(self.qca,event),sort_keys=True,separators=(',',':')).encode()
            event['witnessSha256'] = diag.digest(blob)

    def scan(self):
        from unittest.mock import patch
        spec = importlib.util.spec_from_file_location("io_proof", SPEC.origin.replace(
            "scene_diagnostics.py", "supplement_cleanup_evidence.py"))
        io = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(io)
        scene = self.raw['scene']
        hashes = dict(proof=self.write(self.root/(scene+'.proof.json'),self.proof),
                      result=self.write(self.root/(scene+'.result.json'),self.raw))
        self.write(self.root/'index.json',dict(schema=1,source=self.source,runId=self.state.name,
            runtimeSha256=diag.digest((self.state/'runtime.json').read_bytes()),scenes={scene:hashes}))
        for path in (self.console,self.file):
            path.write_text('\n'.join(self.lines))
        with patch.object(diag.subprocess,'check_output',side_effect=[self.head,'']):
            return diag.validate(self.state,self.console,self.file,self.lines,self.lines,io)

    def test_two_independent_sessions_and_exact_copies(self):
        self.assertEqual(set(self.scan()),{(src,n) for src in ('stdout','file') for n in (3,9)})
        self.source = diag.SOURCE
        with self.assertRaises(ValueError):
            self.scan()
        self.raw['upstream'] = diag.SOURCE
        self.seal()
        with self.assertRaises(ValueError):
            self.scan()

    def test_raw_pending_and_single_independent_review(self):
        for k,v in [('verdict','PASS'),('phase','START'),('logGate','PASS'),('realModel',False),
                    ('restored',False),('ready',False),('runtimeManifest','1'*64),('exitCode',False),
                    ('modelPreflight',dict(self.raw['modelPreflight'],authMode='mock')),
                    ('startupSha256','short'),('reviewSha256','f'*64),('upstream',diag.SOURCE),('platform','f'*40)]:
            with self.subTest(k=k):
                old = self.raw[k]
                self.raw[k] = v
                self.seal()
                with self.assertRaises(ValueError):
                    self.scan()
                self.raw[k] = old
        self.seal()
        decisions, reviewed = self.qca['decisions'], self.qca['reviewed']
        row = decisions['decisions'][0]
        for obj,k,v in [(decisions,'attempt','other'),(decisions,'reviewer',' '),(decisions,'decisions',[row,row]),
                        (row,'reason',''),(row,'verdict','FAIL'),(row,'evidenceSha256','c'*64),
                        (reviewed,'verdict','FAIL'),(reviewed,'reviewer','other'),
                        (reviewed['results'][0],'ready',1),(reviewed['results'][0],'reviewReason','changed'),
                        (self.qca,'cleanup',self.qca['cleanup']+' '),(self.qca,'worker',self.qca['worker']+' '),
                        (self.qca,'installFactsSha256','e'*64),(self.raw['digests'],'evidence/progress.log','short')]:
            with self.subTest(k=k):
                old = obj[k]
                obj[k] = v
                with self.assertRaises(ValueError):
                    self.scan()
                obj[k] = old

    def test_cleanup_cannot_be_self_asserted(self):
        c = self.cleanup
        for obj,k,v in [(c,'conversationVaultVerified',False),(c,'nativeCleanup',False),(c,'platformCleanup',False),
                        (c,'nativeDiagnostics',['error']),(c,'workspaceId','21'),(c,'executorId',str(EX+2)),
                        (c['cloudCleanup'],'bindingCount',1),(c['cloudCleanup'],'bindingCount',3),
                        (c['cloudCleanup'],'bindingCount',0),(c['cloudCleanup'],'foreignResourcesPreserved',False),
                        (c['cloudCleanup']['removed'],'vaults',0),(c['nativeEvidence'][2],'sha256','short'),
                        (c['nativeEvidence'][2],'phase','install'),(c['nativeEvidence'][2],'report','other')]:
            with self.subTest(k=k):
                old = obj[k]
                obj[k] = v
                self.seal()
                with self.assertRaises(ValueError):
                    self.scan()
                obj[k] = old

    def test_mixed_proof_source_and_reused_digest(self):
        self.proof['source'] = diag.SOURCE
        with self.assertRaises(ValueError):
            self.scan()
        self.proof.pop('source')
        self.raw['digests']['evidence/progress.log'] = self.raw['reviewSha256']
        self.seal()
        with self.assertRaises(ValueError):
            self.scan()

    def test_extra_clean_session_and_failed_worker(self):
        import json
        extra = [line.replace(SESSION, 'aaaaaaaa'+SESSION[8:]).replace(',734', ',200')
                 for line in self.lines[:2]+self.lines[4:6]]
        self.lines[:0] = extra
        with self.assertRaises(ValueError):
            self.scan()
        del self.lines[:len(extra)]
        self.qca['worker'] = json.dumps(dict(scene=self.raw['scene'], verdict='REVIEW_REQUIRED', exitCode=1))
        self.raw['digests']['evidence/worker-result.json'] = diag.digest(self.qca['worker'].encode())
        self.seal()
        with self.assertRaises(ValueError):
            self.scan()

    def test_replayed_or_uncontrolled_shutdown(self):
        controls = self.proof['controls']
        a,b = controls
        for obj,k,v in [(self.proof,'controls',[a]),(self.proof,'controls',[a,a]),(b,'witnessSha256',a['witnessSha256']),
                        (b,'containerId','1'*12+'0'*52),(b,'kind','process-stop'),(b,'start',a['start']-.1),
                        (self.qca,'cleanedAt',a['start']+.01),(self.qca,'requestedAt',a['end']-.01)]:
            with self.subTest(k=k):
                old = obj[k]
                obj[k] = v
                with self.assertRaises(ValueError):
                    self.scan()
                obj[k] = old
        for i,old,new in [(1,'1'*12,'3'*12),(1,',200',',700'),(2,',734',',300'),(4,',734',',730'),
                          (5,',734',',999'),(8,'WARN','ERROR'),(10,'removed','missing')]:
            with self.subTest(i=i):
                line = self.lines[i]
                self.lines[i] = line.replace(old,new)
                with self.assertRaises(ValueError):
                    self.scan()
                self.lines[i] = line
        self.lines = self.lines[:6]
        with self.assertRaises(ValueError):
            self.scan()
