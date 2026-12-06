"""Local authoring checkpoint. Records imagegen admission; never calls a provider.

One ledger is shared by all three cities. Unknown native/provider work continues
occupying its slot until an actual terminal result is recorded. A timeout only
closes admission; it is not a claim that the remote job was cancelled.
"""
from contextlib import contextmanager
from pathlib import Path
import fcntl, hashlib, json, os, re, shutil, time

SHA=re.compile(r"[a-f0-9]{64}\Z")
RESERVE=20*1024**3
DEADLINE=15*60
TERMINAL={'complete','transient','quota','failed'}

class GenerationLedger:
    def __init__(self, root, now=time.time, free=None):
        self.root=Path(root);self.root.mkdir(parents=True,exist_ok=True)
        if self.root.is_symlink(): raise ValueError('checkpoint-symlink')
        self.now=now;self.free=free or (lambda: shutil.disk_usage(self.root).free)
        self.path=self.root/'generation-checkpoint.json'

    @contextmanager
    def state(self):
        lock=self.root/'generation-checkpoint.lock'
        fd=os.open(lock,os.O_CREAT|os.O_RDWR|os.O_NOFOLLOW,0o600)
        with os.fdopen(fd,'a') as handle:
            fcntl.flock(handle,fcntl.LOCK_EX)
            if self.path.is_symlink(): raise ValueError('checkpoint-symlink')
            data=json.loads(self.path.read_text()) if self.path.exists() else {'schemaVersion':1,'blocked':None,'batches':[],'recoveries':[]}
            if data.get('schemaVersion')!=1: raise ValueError('checkpoint-version')
            self.expire(data)
            try: yield data
            finally:
                # Expiry remains durable even when the attempted admission fails.
                temporary=self.root/'generation-checkpoint.next'
                fd=os.open(temporary,os.O_WRONLY|os.O_CREAT|os.O_TRUNC|os.O_NOFOLLOW,0o600)
                with os.fdopen(fd,'w') as out:
                    json.dump(data,out,ensure_ascii=False,indent=2);out.write('\n');out.flush();os.fsync(out.fileno())
                os.replace(temporary,self.path)

    def expire(self,data):
        for batch in data['batches']:
            for job in batch['jobs']:
                for attempt in job['attempts']:
                    if attempt['status']=='running' and self.now()-attempt['startedAt']>=DEADLINE:
                        attempt['status']='unknown'

    def occupied(self,data):
        return any(a['status'] in ('running','unknown') for b in data['batches'] for j in b['jobs'] for a in j['attempts'])

    def batch(self,data):
        if not data['batches']: raise ValueError('checkpoint-no-batch')
        return data['batches'][-1]

    def create_batch(self, batch_id, binding, jobs, expected_bytes):
        if not isinstance(batch_id,str) or not re.fullmatch(r'[a-z0-9-]{1,100}',batch_id): raise ValueError('checkpoint-batch-id')
        if set(binding)!={'source','mask','recipe'} or any(not SHA.fullmatch(v) for v in binding.values()): raise ValueError('checkpoint-binding')
        if not 1<=len(jobs)<=4 or len({j['id'] for j in jobs})!=len(jobs): raise ValueError('checkpoint-jobs')
        for job in jobs:
            if set(job)!={'id','inputSha256'} or not re.fullmatch(r'[a-z0-9-]{1,100}',job['id']) or not SHA.fullmatch(job['inputSha256']): raise ValueError('checkpoint-job')
        if type(expected_bytes)!=int or expected_bytes<0: raise ValueError('checkpoint-space-estimate')
        with self.state() as data:
            if data['blocked'] or self.occupied(data): raise ValueError('checkpoint-admission-closed')
            if any(b['id']==batch_id for b in data['batches']): raise ValueError('checkpoint-existing-batch')
            inputs=[j['inputSha256'] for j in jobs]
            old={j['inputSha256'] for b in data['batches'] for j in b['jobs']}
            if len(set(inputs))!=len(inputs) or old.intersection(inputs): raise ValueError('checkpoint-input-already-registered')
            if data['batches']:
                for job in self.batch(data)['jobs']:
                    attempts=job['attempts']
                    recovered=bool(attempts) and any(r['blocked']['requestRef']==attempts[-1]['requestRef'] for r in data['recoveries'])
                    if not attempts or attempts[-1]['status']=='transient' and not recovered:
                        raise ValueError('checkpoint-unfinished-batch')
            if self.free()<RESERVE+expected_bytes: raise ValueError('checkpoint-storage-reserve')
            data['batches'].append({'id':batch_id,'binding':dict(binding),'expectedBytes':expected_bytes,
                'createdAt':self.now(),'jobs':[dict(j,attempts=[]) for j in jobs]})

    def admit(self,job_id,request_ref):
        if not isinstance(request_ref,str) or not request_ref.strip(): raise ValueError('checkpoint-request-ref')
        with self.state() as data:
            if data['blocked'] or self.occupied(data): raise ValueError('checkpoint-admission-closed')
            batch=self.batch(data)
            if self.free()<RESERVE+batch['expectedBytes']: raise ValueError('checkpoint-storage-reserve')
            job=next((j for j in batch['jobs'] if j['id']==job_id),None)
            if job is None: raise ValueError('checkpoint-job-missing')
            attempts=job['attempts']
            if attempts and (len(attempts)>=2 or attempts[-1]['status']!='transient'): raise ValueError('checkpoint-retry-forbidden')
            if any(a['requestRef']==request_ref for b in data['batches'] for j in b['jobs'] for a in j['attempts']): raise ValueError('checkpoint-request-reused')
            attempts.append({'requestRef':request_ref,'startedAt':self.now(),'status':'running'})
            return len(attempts)

    def settle(self,request_ref,status,evidence,output=None):
        if status not in TERMINAL or not isinstance(evidence,str) or not evidence.strip(): raise ValueError('checkpoint-terminal-evidence')
        if status=='complete':
            if not isinstance(output,dict) or set(output)!={'file','sha256'}: raise ValueError('checkpoint-output')
            path=self.root/output['file']
            if Path(output['file']).is_absolute() or '..' in Path(output['file']).parts or path.is_symlink() or not path.resolve().is_relative_to(self.root.resolve()): raise ValueError('checkpoint-output-path')
            if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest()!=output['sha256']: raise ValueError('checkpoint-output-digest')
        elif output is not None: raise ValueError('checkpoint-unexpected-output')
        with self.state() as data:
            attempt=next((a for b in data['batches'] for j in b['jobs'] for a in j['attempts'] if a['requestRef']==request_ref),None)
            if attempt is None or attempt['status'] not in ('running','unknown'): raise ValueError('checkpoint-not-inflight')
            attempt.update(status=status,settledAt=self.now(),evidence=evidence)
            if output is not None: attempt['output']=dict(output)
            exhausted=status=='transient' and any(
                len(job['attempts'])>=2 and job['attempts'][-1]['requestRef']==request_ref
                for batch in data['batches'] for job in batch['jobs'])
            if status in ('quota','failed') or exhausted:
                data['blocked']={'reason':'retry-exhausted' if exhausted else status,'requestRef':request_ref}

    def resume(self,evidence):
        if not isinstance(evidence,str) or not evidence.strip(): raise ValueError('checkpoint-recovery-evidence')
        with self.state() as data:
            if self.occupied(data): raise ValueError('checkpoint-unsettled-request')
            if not data['blocked']: raise ValueError('checkpoint-not-blocked')
            data['recoveries'].append({'at':self.now(),'blocked':data['blocked'],'evidence':evidence})
            data['blocked']=None

    def snapshot(self):
        with self.state() as data: return json.loads(json.dumps(data))
