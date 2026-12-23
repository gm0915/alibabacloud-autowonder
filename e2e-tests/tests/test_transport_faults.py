"""Independent Community controls for two deliberate worker faults."""
import importlib.util
import json
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location('gate', Path(__file__).resolve().parents[1]/'lib/scene_diagnostics.py')
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)
TRACE = 'runtime.trace-backpressure-final-answer'
MANAGED = 'managed.trace-backpressure-final-answer'
IDLE = 'legacy.executor-upgrade-capability'
RID = '12345678-aaaa-bbbb-cccc-123456789abc'
T = 1797714284
SHA = 'a'*64


def trace():
    close = dict(generation=1, closeCode=1013, closedAt=T+.35)
    events = [dict(**close, executorId=10, dispatchId=12, replayAccepted=True, sameResultId=True,
                   replayGeneration=3, pendingResults=0, outcomeCount=1, durableArchiveVerified=True)]
    pair = [dict(generation=i, dispatchId=12, resultId=RID, dispatchIdType='int', resultIdType='str') for i in (2,3)]
    transport = dict(handshakes=3, droppedTaskAcks=1, closedGenerations=[1,2,3], overloadCloses=[close],
                     wsErrors=[], wsErrorDetails=[], bytesReadDuringHold=0, holdSeconds=12, holdFinishedSeconds=15,
                     results=[dict(v, success=True, forwarded=True) for v in pair],
                     acks=[dict(v, accepted=True, disposition='ACCEPTED', forwarded=v['generation']==3) for v in pair])
    replay = dict(oldGeneration=2, generation=3, acceptedACK=True, sameResultId=True,
                  oldGenerationClosed=True, pendingResults=0, resultFrames=2)
    pressure = dict(transport=transport, reconnect=replay, platformStatus='SUCCEEDED', dispatchId=12,
                    workitemId=20, providerCompleted=True, toolEffects=1, verifiedInboundOverloads=events,
                    rawEventsArtifact=dict(bytes=512, sha256=SHA), traceArtifact=dict(bytes=128, sha256='b'*64),
                    losslessArchive=dict(originalBytes=512, durableReceipts=1),
                    archivedCanonical=dict(eventCount=8, lastSeq=8, completedSessions=1, completedTurns=1))
    final = dict(actualDeliveryACK=True, providerCompleted=True, pendingConversationFrames=0,
                 providerAnswerCount=1, duplicateAnswerIdempotent=True, deliveryStatus='WRITTEN',
                 persistedFinalReply=dict(bytes=64, sha256='c'*64), transport=transport)
    return dict(status='PASS', scenario=TRACE, transport=transport, verifiedInboundOverloads=events,
                pressureInput=dict(consumedChunks=1536, emitted=[dict(chunks=1536, consumedChunks=1536, completedBeforeRelease=True)]),
                cleanup=dict(ownedAPISoftDeletes=True, errors=[], daemonStopped=True, proxyStopped=True),
                checks=dict(pressure=pressure, criticalQuestion=final),
                reconnectExpectation=dict(dispatchId=12, resultId=RID, oldGeneration=2, outboxPending=False))


class TransportFaultTest(unittest.TestCase):
    def setUp(self):
        self.t = trace()
        self.idle = dict(executorId=10, dispatchIds=[12], startedAt=T+.45, finishedAt=T+1.85)
        self.busy = dict(dispatchId=12, requestId=RID, dispatchStatus='SUCCEEDED', restartStatus='COMPLETED',
                         oldVersion='0.3.7', newVersion='0.3.64', oldStartedAt=SHA, newStartedAt='b'*64,
                         progressBeforeDisconnect='c'*64, progressAfterReconnect='d'*64)
        self.summary = dict(verdict='PASS', targetVersion='0.3.64', cleanup=dict(confirmed=True, errors=[]),
                            runtimeDiagnostics=dict(confirmed=True, errors=[], verdict='PASS', phases=['busy']))

    def proof(self, scene=TRACE):
        docs = {'worker-result.json':dict(scene=scene, verdict='PASS', exitCode=0)}
        if scene == IDLE:
            docs.update({'upgrade-capability/diagnostic-expectations.json':dict(idleRestartNotifySendFailures=self.idle),
                         'upgrade-capability/upgrade-summary.json':self.summary,
                         'upgrade-capability/busy-reconnect/busy-reconnect-result.json':self.busy})
        else:
            docs['trace-backpressure-result.json'] = self.t
            if scene == MANAGED:
                docs['normal-result.json'] = dict(verdict='PASS', cleanup=True, platformCleanup=True,
                                                  business=dict(traceStatus='PASS', executorId='10'))
            else:
                docs['diagnostic-expectations.json'] = dict(verifiedInboundOverloads=self.t['verifiedInboundOverloads'])
        proof = dict(scene=scene, started=T, finished=T+3, executors=[[10,5,7]], artifacts=[[1,5,20,12,10]],
                     transportFault={k:json.dumps(v) for k,v in docs.items()})
        result = dict(scene=scene, runId='run', verdict='PASS', exitCode=0, ready=True, started=T, realModel=False,
                      runtimeManifest=SHA)
        hashes = {k:gate.digest(v.encode()) for k,v in proof['transportFault'].items()}
        if scene == MANAGED:
            result.update(upstream=gate.SOURCE_152, platform='h', finished=T+3, restored=True, appRestarted=False,
                          digests={'evidence/'+k:v for k,v in hashes.items()})
        else:
            result.update(source=gate.SOURCE_152, candidate='h', seconds=3, cleanupConfirmed=True,
                          execution='linux/arm64', receipts={k:dict(sha256=v) for k,v in hashes.items()})
        return proof,result

    def verify(self, scene=TRACE):
        proof,result=self.proof(scene)
        gate.check_result(result,proof,'run','h',SHA,gate.SOURCE_152)

    def test_input_locked_and_digest_bound(self):
        for scene in [TRACE,MANAGED,IDLE]:
            self.verify(scene)
            proof,result=self.proof(scene)
            key='upstream' if scene==MANAGED else 'source'
            with self.assertRaises(ValueError):
                gate.check_result(dict(result,**{key:gate.SOURCE}),proof,'run','h',SHA,gate.SOURCE)
            proof['transportFault']['worker-result.json']+=' '
            with self.assertRaises(ValueError):
                gate.check_result(result,proof,'run','h',SHA,gate.SOURCE_152)
            del proof['transportFault']['worker-result.json']
            with self.assertRaises(ValueError):
                gate.check_result(result,proof,'run','h',SHA,gate.SOURCE_152)

    def test_overload_requires_real_replay_and_archive(self):
        j=self.t
        t=j['transport']
        p=j['checks']['pressure']
        for item,key,value in [(j['verifiedInboundOverloads'][0],'pendingResults',False),
                               (j['verifiedInboundOverloads'][0],'closeCode',1001),
                               (j['verifiedInboundOverloads'][0],'durableArchiveVerified',False),
                               (j['verifiedInboundOverloads'][0],'outcomeCount',2),
                               (t['acks'][0],'forwarded',True),(t['acks'][1],'accepted',False),
                               (t['results'][1],'resultId','0'*36),(t,'handshakes',4),
                               (t,'bytesReadDuringHold',1),(p['losslessArchive'],'durableReceipts',0),
                               (p['reconnect'],'oldGeneration',1),(p['archivedCanonical'],'lastSeq',7),
                               (j['checks']['criticalQuestion'],'actualDeliveryACK',False),
                               (j['cleanup'],'errors',['failed']),(t,'wsErrors',[{'generation':1}])]:
            with self.subTest(key=key):
                old=item[key]
                item[key]=value
                with self.assertRaises(ValueError):
                    self.verify()
                item[key]=old

    def test_idle_declaration_cannot_replace_restart(self):
        for obj,key,value in [(self.idle,'dispatchIds',[13]),(self.idle,'startedAt',T-1),
                              (self.busy,'dispatchStatus','FAILED'),(self.busy,'newVersion','0.3.7'),
                              (self.busy,'newStartedAt',SHA),(self.busy,'progressAfterReconnect','c'*64),
                              (self.busy,'restartStatus','WAITING_IDLE'),(self.summary['cleanup'],'confirmed',False)]:
            old=obj[key]
            obj[key]=value
            with self.assertRaises(ValueError):
                self.verify(IDLE)
            obj[key]=old

    def records(self, scene):
        busy=scene==IDLE
        proof,_=self.proof(scene)
        lines=[]
        controls=[]
        def emit(ms, logger, message, level='INFO', context='|', thread='socket'):
            lines.append(f'2026-12-19 21:04:44,{ms:03d}|{level}|{context}|{logger}|{thread}|{message}')
        def session(i,lo,hi,kind=None):
            sid=str(i)+RID[1:]
            emit(lo,'SessionRegistry',f'session register executorId=10 sessionId={sid}')
            emit(lo+1,'ExecutorWsEndpoint','executor connected executorId=10 agentId=7 tenantId=5 capacity=1')
            if kind:
                emit(hi-5,'ExecutorWsEndpoint','WS error executorId=10 java.io.EOFException','WARN')
                controls.append(dict(executorId=10,sessionId=sid,kind=kind,start=T+.52,end=T+.701))
            emit(hi,'SessionRegistry',f'session removed executorId=10 sessionId={sid}')
            emit(hi+1,'ExecutorWsEndpoint','executor disconnected executorId=10')
        def finished(ms):
            emit(ms,'InboundFrameScheduler','inbound frame finished executorId=10 dispatchId=12 '
                 'type=TASK_RESULT queueMs=0 processingMs=1',thread='result')
        if scene==MANAGED:
            session(0,10,70,'restart')
        session(1,100,351,'upgrade' if busy else None)
        session(2,400,600,'upgrade' if busy else 'recovery')
        session(3,700,900,'process-stop')
        emit(120,'InboundFrameRouter','inbound TASK_ACK dispatchId=12 executorId=10')
        emit(130,'DispatchService','dispatch transition dispatchId=12 status=RUNNING version=4')
        emit(500,'DispatchService','dispatch transition dispatchId=12 status=SUCCEEDED version=5',thread='result')
        emit(520,'DispatchResultCoordinator','dispatch result committed dispatchId=12 transactionMs=4 afterCommitMs=2',thread='result')
        finished(605 if busy else 540)
        finished(710)
        if busy:
            path='/api/executors/10/launch-command/apply'
            emit(200,'BizLoggerFilter',f'Response finished requestPath={path} status=200 elapsedMs=1',
                 context=RID+'|POST '+path)
            emit(599,'InboundFrameRouter','result ack send failed dispatchId=12 executorId=10 '
                 'java.io.IOException: java.io.IOException: Broken pipe','WARN',thread='result')
            finished(730)
        else:
            emit(349,'InboundFrameScheduler','inbound frame queue full executorId=10 dispatchId=12 '
                 'type=TASK_PROGRESS; closing session for replay','WARN')
        lines.sort()
        proof['controls']=controls
        return proof,lines

    def claim(self,proof,lines):
        rows=[(i,line.split('|',6)) for i,line in enumerate(lines,1) if '|' in line]
        return gate.fault_claim(proof,rows,lines)

    def test_session_and_business_boundaries(self):
        proof,lines=self.records(TRACE)
        self.assertEqual(self.claim(proof,lines)[1],'inbound_overload/10/12')
        for old,new in [('status=SUCCEEDED','status=FAILED'),('TASK_ACK','TASK_BUSY'),
                        ('44,349','44,352'),('type=TASK_PROGRESS','type=TASK_RESULT'),
                        ('dispatch result committed','not committed')]:
            altered=[l.replace(old,new) for l in lines]
            with self.assertRaises(ValueError):
                self.claim(proof,altered)
        with self.assertRaises(ValueError):
            self.claim(dict(proof,controls=[]),lines)
        with self.assertRaises(ValueError):
            self.claim(proof,lines+[next(l for l in lines if 'queue full' in l)])
        proof.pop('transportFault')
        with self.assertRaises(ValueError):
            self.claim(proof,lines)

    def test_broken_pipe_needs_exact_write_path(self):
        proof,lines=self.records(IDLE)
        with self.assertRaises(ValueError):
            self.claim(proof,lines)

    def test_managed_proxy_restart_and_recovery_are_distinct(self):
        proof,lines=self.records(MANAGED)
        self.assertEqual(self.claim(proof,lines)[1],'inbound_overload/10/12')
        with self.assertRaises(ValueError):
            self.claim(dict(proof,controls=proof['controls'][1:]),lines)
        proof['controls'][1]['start'] -= .1
        with self.assertRaises(ValueError):
            self.claim(proof,lines)

    def test_repeated_result_from_different_dispatch(self):
        self.t['transport']['acks'].append(dict(self.t['transport']['acks'][1],dispatchId=99))
        with self.assertRaises(ValueError):
            self.verify()

    def test_only_idle_descriptor_close_after_final_read(self):
        import copy
        t=self.t['transport']=copy.deepcopy(self.t['transport'])
        late=dict(generation=3,direction='server',reason='WS_IO_ERROR')
        t['wsErrors']=[late]
        detail=dict(late,operation='read_frame',errorType='OSError',errno=9,relativeSeconds=16,partialMessage=False)
        t['wsErrorDetails']=[detail]
        self.verify()
        for k,v in [('errno',32),('partialMessage',True),('relativeSeconds',14),('operation','write_frame')]:
            old=detail[k]
            detail[k]=v
            with self.assertRaises(ValueError):
                self.verify()
            detail[k]=old
