import hashlib,json,tempfile,unittest
from pathlib import Path
from city_batch import GenerationLedger,RESERVE,DEADLINE

class CityBatch(unittest.TestCase):
    def fixture(self,root,n=1):
        clock=[1000]
        ledger=GenerationLedger(root,now=lambda:clock[0],free=lambda:RESERVE+100)
        binding={k:'a'*64 for k in ['source','mask','recipe']}
        jobs=[{'id':f'job-{i}','inputSha256':hashlib.sha256(str(i).encode()).hexdigest()} for i in range(n)]
        ledger.create_batch('batch-1',binding,jobs,100)
        return ledger,clock,binding,jobs

    def test_four_jobs_and_one_retry_bound_the_batch_to_eight_calls(self):
        with tempfile.TemporaryDirectory() as root:
            ledger,clock,binding,jobs=self.fixture(root,4)
            for job in jobs:
                self.assertEqual(ledger.admit(job['id'],job['id']+'-1'),1)
                with self.assertRaisesRegex(ValueError,'admission-closed'):ledger.admit(job['id'], 'duplicate')
                ledger.settle(job['id']+'-1','transient','provider returned explicit temporary error')
                self.assertEqual(ledger.admit(job['id'],job['id']+'-2'),2)
                ledger.settle(job['id']+'-2','transient','second explicit failure')
                with self.assertRaisesRegex(ValueError,'admission-closed'):ledger.admit(job['id'],job['id']+'-3')
                ledger.resume('explicit recovery of provider; failed history remains, next job may run')
                with self.assertRaisesRegex(ValueError,'retry-forbidden'):ledger.admit(job['id'],job['id']+'-3')
            state=ledger.snapshot()
            self.assertEqual(sum(len(j['attempts']) for j in state['batches'][0]['jobs']),8)
            self.assertFalse(any(a['status']=='complete' for j in state['batches'][0]['jobs'] for a in j['attempts']))
            with self.assertRaisesRegex(ValueError,'already-registered'):ledger.create_batch('batch-2',binding,jobs,100)

    def test_late_result_occupies_slot_across_restart_and_does_not_consume_retry(self):
        with tempfile.TemporaryDirectory() as root:
            ledger,clock,binding,jobs=self.fixture(root)
            ledger.admit('job-0','call-1');clock[0]+=DEADLINE
            reopened=GenerationLedger(root,now=lambda:clock[0],free=lambda:RESERVE+100)
            with self.assertRaisesRegex(ValueError,'closed'):reopened.admit('job-0','retry')
            self.assertEqual(reopened.snapshot()['batches'][0]['jobs'][0]['attempts'][0]['status'],'unknown')
            with self.assertRaisesRegex(ValueError,'unsettled'):reopened.resume('time elapsed is not settlement')
            with self.assertRaisesRegex(ValueError,'closed'):reopened.create_batch('batch-2',binding,jobs,100)
            reopened.settle('call-1','transient','actual late failure callback')
            self.assertEqual(reopened.admit('job-0','call-2'),2)

    def test_quota_cannot_be_bypassed_by_new_batch_or_retry(self):
        with tempfile.TemporaryDirectory() as root:
            ledger,clock,binding,jobs=self.fixture(root)
            ledger.admit('job-0','call-1');ledger.settle('call-1','quota','quota response')
            with self.assertRaisesRegex(ValueError,'closed'):ledger.create_batch('batch-2',binding,jobs,100)
            with self.assertRaisesRegex(ValueError,'recovery'):ledger.resume('')
            ledger.resume('explicit provider quota recovery confirmation')
            with self.assertRaisesRegex(ValueError,'retry-forbidden'):ledger.admit('job-0','call-2')
            # New design inputs may follow explicit recovery; failed history remains.
            ledger.create_batch('batch-2',binding,[{'id':'new-design','inputSha256':'c'*64}],100)
            self.assertEqual(len(ledger.snapshot()['batches']),2)

    def test_completed_output_identity_is_preserved_and_not_regenerated(self):
        with tempfile.TemporaryDirectory() as root:
            ledger,clock,binding,jobs=self.fixture(root)
            ledger.admit('job-0','call-1');path=Path(root)/'painting.png';path.write_bytes(b'fixture')
            output={'file':path.name,'sha256':hashlib.sha256(path.read_bytes()).hexdigest()}
            ledger.settle('call-1','complete','completed tool result',output)
            before=Path(ledger.path).read_bytes()
            with self.assertRaisesRegex(ValueError,'retry-forbidden'):ledger.admit('job-0','call-2')
            self.assertEqual(Path(ledger.path).read_bytes(),before)
            self.assertEqual(ledger.snapshot()['batches'][0]['binding'],binding)

    def test_plan_space_and_output_fail_closed(self):
        with tempfile.TemporaryDirectory() as root:
            ledger,clock,binding,jobs=self.fixture(root)
            with self.assertRaisesRegex(ValueError,'unfinished'):ledger.create_batch('batch-2',binding,[{'id':'next','inputSha256':'c'*64}],0)
            ledger.free=lambda:RESERVE+99
            with self.assertRaisesRegex(ValueError,'storage'):ledger.admit('job-0','call-1')
            ledger.free=lambda:RESERVE+100;ledger.admit('job-0','call-1')
            with self.assertRaisesRegex(ValueError,'path'):ledger.settle('call-1','complete','result',{'file':'../elsewhere','sha256':'a'*64})
            with self.assertRaisesRegex(ValueError,'digest'):ledger.settle('call-1','complete','result',{'file':'missing','sha256':'a'*64})
            self.assertEqual(ledger.snapshot()['batches'][0]['jobs'][0]['attempts'][0]['status'],'running')

    def test_exhausted_retry_blocks_fresh_input_batch_until_explicit_recovery(self):
        with tempfile.TemporaryDirectory() as root:
            ledger,clock,binding,jobs=self.fixture(root)
            for ref in ['first','retry']:
                ledger.admit('job-0',ref);ledger.settle(ref,'transient','actual transient failure')
            reopened=GenerationLedger(root,now=lambda:clock[0],free=lambda:RESERVE+100)
            replacement=[{'id':'replacement','inputSha256':'c'*64}]
            self.assertEqual(reopened.snapshot()['blocked']['reason'],'retry-exhausted')
            with self.assertRaisesRegex(ValueError,'admission-closed'):
                reopened.create_batch('batch-2',binding,replacement,100)
            reopened.resume('provider recovery confirmed; replacement design will cover the failed cell')
            reopened.create_batch('batch-2',binding,replacement,100)
            self.assertEqual(reopened.admit('replacement','replacement-call'),1)
            state=reopened.snapshot()
            self.assertEqual(len(state['batches'][0]['jobs'][0]['attempts']),2)
            self.assertEqual(state['recoveries'][0]['blocked']['requestRef'],'retry')
