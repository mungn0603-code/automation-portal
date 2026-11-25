"""Synthetic contracts only: mock bytes are NOT encrypted or Drive uploads."""
import contextlib
import copy
import hashlib
import gzip
import importlib.util
import io
import json
import os
from pathlib import Path
import signal
import tarfile
import unittest
from unittest.mock import patch
import test_backup as fixtures

spec=importlib.util.spec_from_file_location('f19_external',Path(__file__).resolve().parents[2]/'ops/backup_external.py')
e=importlib.util.module_from_spec(spec)
spec.loader.exec_module(e)
b=e.b


class FakeStore(e.StorageAdapter):
    mode='synthetic'
    def __init__(self):
        self.connected=True
        self.session='e'*64
        self.calls=0
        self.hook=None
    def observe(self,path,expected_id,*,timeout):
        self.calls+=1
        if self.hook: self.hook(self)
        return {'store_id':expected_id,'session':self.session,'connected':self.connected}


class FakeCrypto:
    mode='mock'
    PREFIX=b'NONENCRYPTED-SYNTHETIC-CONTRACT\n'
    def __init__(self):
        self.calls=0
        self.fail_at=None
        self.hook=None
        self.bad_key=False
    def ready(self): pass
    def encrypt(self,source,destination,*,timeout):
        self.calls+=1
        with b.reader(source) as incoming,e.owned_output(destination) as outgoing:
            outgoing.write(self.PREFIX)
            if self.hook: self.hook()
            if self.calls==self.fail_at: b.fail('MOCK_ENCRYPTION_FAILED')
            for block in iter(lambda:incoming.read(e.CHUNK),b''):
                outgoing.write(block)
    def decrypt(self,source,destination,identity_file,*,timeout):
        with b.reader(source) as incoming,e.owned_output(destination) as outgoing:
            if incoming.read(len(self.PREFIX))!=self.PREFIX: b.fail('MOCK_DECRYPTION_FAILED')
            if self.bad_key:
                outgoing.write(b'partial')
                b.fail('MOCK_WRONG_IDENTITY')
            for block in iter(lambda:incoming.read(e.CHUNK),b''):
                outgoing.write(block)


class ExternalTests(unittest.TestCase):
    def setUp(self):
        fixture=fixtures.BackupTests()
        fixture.setUp()
        self.addCleanup(fixture.doCleanups)
        self.fixture=fixture
        self.bundle=fixture.make_bundle()
        self.root=fixture.root
        self.scratch=self.root/'scratch'
        self.store=self.root/'mock-store'
        self.keys=self.root/'key-references'
        for path in (self.scratch,self.store,self.keys): path.mkdir(mode=0o700)
        self.recipient=self.keys/'public-reference'
        self.recipient.write_text('not-a-real-key',encoding='utf-8')
        self.identity=self.keys/'offline-reference'
        self.identity.write_text('not-a-real-private-key',encoding='utf-8')
        self.identity.chmod(0o600)
        self.config=self.root/'external.json'
        self.cfg={'scratch_root':str(self.scratch),'external_root':str(self.store),'store_id':'d'*64,
                  'documents_dir':str(fixture.docs),'database_dir':str(fixture.db),
                  'recipients_file':str(self.recipient),'age_binary':str(self.keys/'missing-age'),
                  'age_sha256':'0'*64,'compression':'none','reserve_bytes':1024,
                  'stream_cache_reserve_bytes':1024,'max_package_bytes':64*e.CHUNK,
                  'max_files':1000,'timeout_seconds':30}
        self.save()
        b.write_json(self.store/'.f19-store.json',{'format':'f19-store-v1','store_id':'d'*64})
        self.storage=FakeStore()
        self.crypto=FakeCrypto()
        self.original=self.snapshot(self.bundle)
        self.block=patch.object(e.pg,'command',side_effect=AssertionError('External process forbidden'))
        self.block.start(); self.addCleanup(self.block.stop)
    def tearDown(self):
        self.assertEqual(self.original,self.snapshot(self.bundle),'Original local bundle changed')
    def snapshot(self,root):
        return {str(p.relative_to(root)):hashlib.sha256(p.read_bytes()).hexdigest() for p in root.rglob('*') if p.is_file()}
    def save(self): self.config.write_text(json.dumps(self.cfg),encoding='utf-8')
    def run_external(self):
        return e.externalize(self.bundle,self.config,storage=self.storage,crypto=self.crypto)
    def receipts(self): return sorted(self.store.glob('*.receipt.json'))
    def run_state(self):
        paths=sorted(self.scratch.glob('*/result.json'))
        return b.read_json(paths[-1])
    def assert_no_plain(self):
        self.assertFalse(list(self.scratch.rglob('*.tar')))
    def make_package(self,kind='db'):
        cfg=e.load_config(self.config)
        bundle,manifest,seal=e.select(self.bundle)
        run,_=e.make_run(cfg)
        path=run/'package.tar'
        with e.OwnedOutputs(run,cfg).active(): e.package(bundle,manifest,seal,kind,path,cfg)
        return path,cfg,manifest,seal
    def rewrite_tar(self,path,mutate):
        with tarfile.open(path,'r:*') as archive:
            members=[(copy.copy(m),archive.extractfile(m).read()) for m in archive]
        members=mutate(members)
        with tarfile.open(path,'w',format=tarfile.USTAR_FORMAT) as archive:
            for member,data in members:
                member.size=len(data)
                archive.addfile(member,io.BytesIO(data))
    def assert_package_rejected(self,mutate):
        path,cfg,manifest,seal=self.make_package()
        self.rewrite_tar(path,mutate)
        with self.assertRaises(b.BackupError): e.verify_package(path,cfg,manifest['backup_id'],'db',seal)

    def test_normal_independent_packages_and_false_remote_flags(self):
        result=self.run_external()
        self.assertEqual(set(result['packages']),{'db','pdf'})
        self.assertEqual(len(self.receipts()),2)
        for kind,value in result['packages'].items():
            receipt=value['receipt']
            self.assertEqual(receipt['backup_id'],self.bundle.name)
            self.assertTrue(receipt['status']['external_copy_verified'])
            for flag in ('remote_upload_confirmed','remote_integrity_verified','external_verified','restore_verified'):
                self.assertIs(receipt['status'][flag],False)
            self.assertEqual(set(receipt),{'format','backup_id','run_id','kind','source_manifest_sha256','ciphertext','mode','crypto','status'})
            self.assertNotIn(str(self.root),json.dumps(receipt))
            self.assertNotIn('private-name',json.dumps(receipt))
        self.assert_no_plain()
    def test_no_adapter_fails_before_writes(self):
        with self.assertRaisesRegex(b.BackupError,'STORAGE_ADAPTER_UNAVAILABLE'):
            e.externalize(self.bundle,self.config)
        self.assertEqual(list(self.scratch.iterdir()),[])
    def test_disabled_adapter_is_rejected(self):
        with self.assertRaisesRegex(b.BackupError,'STORAGE_ADAPTER_UNAVAILABLE'):
            e.externalize(self.bundle,self.config,storage=e.StorageAdapter(),crypto=self.crypto)
    def test_mock_cannot_be_used_as_operational_crypto(self):
        self.storage.mode='operational'
        with self.assertRaisesRegex(b.BackupError,'STORAGE_ADAPTER_UNAVAILABLE'):
            self.run_external()
    def test_cli_error_sanitizes_paths_and_secrets(self):
        out=io.StringIO()
        with contextlib.redirect_stderr(out):
            code=e.main(['externalize',str(self.bundle),'--config',str(self.config)])
        self.assertEqual(code,1)
        self.assertNotIn(str(self.root),out.getvalue())
        self.assertNotIn('synthetic-only',out.getvalue())
    def test_incomplete_local_bundle_rejected(self):
        (self.bundle/'publication-pending.json').write_text('{}',encoding='utf-8')
        self.original=self.snapshot(self.bundle)
        with self.assertRaises(b.BackupError): self.run_external()
        self.assertEqual(self.crypto.calls,0)
    def test_local_tamper_rejected(self):
        (self.bundle/'database.dump').write_bytes(b'tampered')
        self.original=self.snapshot(self.bundle)
        with self.assertRaises(b.BackupError): self.run_external()
    def test_gzip_and_none_packages_validate(self):
        for compression in ('none','gzip'):
            with self.subTest(compression=compression):
                self.cfg['compression']=compression; self.save()
                path,cfg,manifest,seal=self.make_package()
                self.assertTrue(e.verify_package(path,cfg,manifest['backup_id'],'db',seal)['package_verified'])
    def test_package_provenance_mismatch(self):
        path,cfg,manifest,seal=self.make_package()
        for identity,kind,digest in (('wrong','db',seal),(manifest['backup_id'],'pdf',seal),(manifest['backup_id'],'db','f'*64)):
            with self.subTest(identity=identity,kind=kind),self.assertRaises(b.BackupError):
                e.verify_package(path,cfg,identity,kind,digest)
    def test_package_duplicate_member(self):
        self.assert_package_rejected(lambda rows:rows+[rows[-1]])
    def test_package_missing_member(self):
        self.assert_package_rejected(lambda rows:rows[:-1])
    def test_package_traversal(self):
        def mutate(rows): rows[-1][0].name='../outside'; return rows
        self.assert_package_rejected(mutate)
    def test_package_absolute_member(self):
        def mutate(rows): rows[-1][0].name='/outside'; return rows
        self.assert_package_rejected(mutate)
    def test_package_symlink(self):
        def mutate(rows): rows[-1][0].type=tarfile.SYMTYPE; rows[-1][0].linkname='outside'; return rows
        self.assert_package_rejected(mutate)
    def test_package_hardlink(self):
        def mutate(rows): rows[-1][0].type=tarfile.LNKTYPE; rows[-1][0].linkname='database.dump'; return rows
        self.assert_package_rejected(mutate)
    def test_package_special_member(self):
        def mutate(rows): rows[-1][0].type=tarfile.FIFOTYPE; return rows
        self.assert_package_rejected(mutate)
    def test_package_modified_content(self):
        self.assert_package_rejected(lambda rows:rows[:-1]+[(rows[-1][0],b'tampered')])
    def test_corrupted_archive(self):
        path,cfg,manifest,seal=self.make_package()
        path.write_bytes(b'broken ZIP or TAR')
        with self.assertRaises(b.BackupError): e.verify_package(path,cfg,manifest['backup_id'],'db',seal)
    def test_package_size_limit(self):
        path,cfg,manifest,seal=self.make_package(); cfg['max_package_bytes']=1
        with self.assertRaisesRegex(b.BackupError,'LIMIT'):
            e.verify_package(path,cfg,manifest['backup_id'],'db',seal)
    def test_package_file_count_limit(self):
        path,cfg,manifest,seal=self.make_package(); cfg['max_files']=1
        with self.assertRaisesRegex(b.BackupError,'LIMIT'):
            e.verify_package(path,cfg,manifest['backup_id'],'db',seal)
    def test_missing_age_fails_closed(self):
        with self.assertRaises(b.BackupError): e.Age(e.load_config(self.config)).ready()
    def test_age_binary_digest_and_native_public_reference(self):
        binary=self.keys/'candidate-binary'; binary.write_bytes(b'not-executed'); binary.chmod(0o700)
        self.cfg['age_binary']=str(binary); self.save()
        with self.assertRaisesRegex(b.BackupError,'DIGEST'):
            e.Age(e.load_config(self.config)).ready()
        self.cfg['age_sha256']=hashlib.sha256(binary.read_bytes()).hexdigest(); self.save()
        with self.assertRaisesRegex(b.BackupError,'RECIPIENT'):
            e.Age(e.load_config(self.config)).ready()
    def test_crypto_failure_preserves_original_and_removes_plain(self):
        self.crypto.fail_at=1
        with self.assertRaisesRegex(b.BackupError,'MOCK_ENCRYPTION_FAILED'): self.run_external()
        self.assert_no_plain(); self.assertEqual(self.receipts(),[])
        self.assertFalse(self.run_state()['packages']['db']['status']['encryption_complete'])
    def test_db_success_pdf_failure_is_not_overall_success(self):
        self.crypto.fail_at=2
        with self.assertRaises(b.BackupError): self.run_external()
        state=self.run_state()
        self.assertTrue(state['packages']['db']['status']['external_copy_verified'])
        self.assertFalse(state['packages']['pdf']['status']['external_copy_complete'])
        self.assertFalse(state['external_verified'])
        self.assertEqual(len(self.receipts()),1); self.assert_no_plain()
    def test_disconnected_store_rejected(self):
        self.storage.connected=False
        with self.assertRaisesRegex(b.BackupError,'STORE_CONNECTION'): self.run_external()
        self.assertEqual(self.crypto.calls,0)
    def test_ordinary_folder_marker_is_not_connection_proof(self):
        with self.assertRaisesRegex(b.BackupError,'STORAGE_ADAPTER_UNAVAILABLE'):
            e.StoreProbe(e.load_config(self.config),e.StorageAdapter()).check()
    def test_session_replacement_detected(self):
        def hook(store):
            if store.calls==2: store.session='f'*64
        self.storage.hook=hook
        with self.assertRaisesRegex(b.BackupError,'STORE_SESSION_CHANGED'): self.run_external()
    def test_marker_replacement_detected(self):
        def hook():
            (self.store/'.f19-store.json').write_text('{}',encoding='utf-8')
        self.crypto.hook=hook
        with self.assertRaisesRegex(b.BackupError,'STORE_MARKER'): self.run_external()
        self.assert_no_plain()
    def test_existing_backup_never_overwritten(self):
        self.run_external(); before=self.snapshot(self.store)
        with self.assertRaisesRegex(b.BackupError,'ALREADY_EXISTS'): self.run_external()
        self.assertEqual(before,self.snapshot(self.store))
    def test_copy_failure_leaves_pending_no_receipt(self):
        with patch.object(e,'copy_cipher',side_effect=b.BackupError('COPY_FAILED')):
            with self.assertRaises(b.BackupError): self.run_external()
        self.assertTrue(list(self.store.glob('*.pending.json')))
        self.assertFalse(self.receipts()); self.assert_no_plain()
    def test_copy_readback_checksum_failure(self):
        cfg=e.load_config(self.config); probe=e.StoreProbe(cfg,self.storage)
        source=self.root/'cipher-source'; source.write_bytes(b'cipher')
        with self.assertRaisesRegex(b.BackupError,'COPY_CHECKSUM'):
            e.copy_cipher(source,self.store/'partial',{'size':6,'sha256':'f'*64},probe,cfg)
    def test_mid_copy_disconnect(self):
        def hook(store):
            if store.calls>5: store.connected=False
        self.storage.hook=hook
        with self.assertRaises(b.BackupError): self.run_external()
    def test_external_tamper_rejected(self):
        self.run_external(); receipt=self.receipts()[0]; r=b.read_json(receipt)
        (self.store/r['ciphertext']['filename']).write_bytes(b'altered')
        with self.assertRaisesRegex(b.BackupError,'CHECKSUM'):
            e.verify_external(receipt,self.config,storage=self.storage)
    def test_pending_receipt_not_accepted(self):
        self.run_external(); receipt=self.receipts()[0]; r=b.read_json(receipt)
        (self.store/('.'+r['ciphertext']['filename']+'.pending.json')).write_text('{}',encoding='utf-8')
        with self.assertRaisesRegex(b.BackupError,'UNCONFIRMED'):
            e.verify_external(receipt,self.config,storage=self.storage)
    def test_receipt_cannot_promote_remote_status(self):
        self.run_external(); receipt=self.receipts()[0]; r=b.read_json(receipt)
        r['status']['external_verified']=True; receipt.write_text(json.dumps(r),encoding='utf-8')
        with self.assertRaisesRegex(b.BackupError,'INVALID_EXTERNAL_RECEIPT'):
            e.verify_external(receipt,self.config,storage=self.storage)
    def test_config_cannot_promote_remote_status(self):
        self.cfg['external_verified']=True; self.save()
        with self.assertRaisesRegex(b.BackupError,'INVALID_EXTERNAL_CONFIG'): self.run_external()
    def test_config_path_overlap(self):
        self.cfg['external_root']=str(self.fixture.docs); self.save()
        with self.assertRaisesRegex(b.BackupError,'OVERLAP'): self.run_external()
    def test_insufficient_disk_fails_without_deleting_backup(self):
        with patch.object(b,'space',side_effect=b.BackupError('INSUFFICIENT_DISK')):
            with self.assertRaisesRegex(b.BackupError,'DISK'): self.run_external()
        self.assertEqual(self.crypto.calls,0)
    def test_config_change_during_encrypt_detected(self):
        self.crypto.hook=lambda:self.recipient.write_text('changed',encoding='utf-8')
        with self.assertRaisesRegex(b.BackupError,'CONFIG_CHANGED'): self.run_external()
        self.assert_no_plain(); self.assertFalse(self.receipts())
    def test_cancel_cleans_plain_and_restores_signal_handlers(self):
        before=signal.getsignal(signal.SIGINT)
        def cancel(): raise KeyboardInterrupt()
        self.crypto.hook=cancel
        with self.assertRaises(KeyboardInterrupt): self.run_external()
        self.assertIs(signal.getsignal(signal.SIGINT),before); self.assert_no_plain()
    def test_timeout_fails_before_publishing(self):
        with patch.object(e.time,'monotonic',side_effect=[0,31,32,33,34]):
            with self.assertRaisesRegex(b.BackupError,'TIMEOUT'): self.run_external()
        self.assertFalse(self.receipts())
    def test_db_only_restore_plan_independent_of_pdf_retention(self):
        self.run_external()
        receipts=self.receipts(); db=[p for p in receipts if '-db.age' in p.name][0]
        pdf=[p for p in receipts if '-pdf.age' in p.name][0]
        (self.store/b.read_json(pdf)['ciphertext']['filename']).unlink(); pdf.unlink()
        plan=e.external_restore_plan([db],self.config,storage=self.storage)
        self.assertEqual(plan['scope'],'db_only'); self.assertFalse(plan['restore_verified'])
        self.assertFalse(plan['execution_performed'])
    def test_full_restore_plan_and_duplicate_rejection(self):
        self.run_external(); receipts=self.receipts()
        self.assertEqual(e.external_restore_plan(receipts,self.config,storage=self.storage)['scope'],'db_pdf')
        with self.assertRaisesRegex(b.BackupError,'DUPLICATE'):
            e.external_restore_plan([receipts[0]]*2,self.config,storage=self.storage)
    def test_decrypt_contract_no_actual_restore(self):
        self.run_external()
        for receipt in self.receipts():
            result=e.decrypt_verify(receipt,self.config,self.identity,storage=self.storage,crypto=self.crypto)
            self.assertTrue(result['package_verified']); self.assertFalse(result['cryptographic_verification'])
            self.assertFalse(result['restore_verified'])
        self.assert_no_plain()
    def test_wrong_identity_contract_cleans_partial_plain(self):
        self.run_external(); self.crypto.bad_key=True
        with self.assertRaisesRegex(b.BackupError,'MOCK_WRONG_IDENTITY'):
            e.decrypt_verify(self.receipts()[0],self.config,self.identity,storage=self.storage,crypto=self.crypto)
        self.assert_no_plain()
    def test_hardlinked_cipher_rejected(self):
        self.run_external(); receipt=self.receipts()[0]; r=b.read_json(receipt)
        try: os.link(self.store/r['ciphertext']['filename'],self.root/'hardlink')
        except OSError as error: self.skipTest('Hard links unavailable: '+type(error).__name__)
        with self.assertRaises(b.BackupError): e.verify_external(receipt,self.config,storage=self.storage)
    def test_symlink_store_rejected(self):
        alias=self.root/'alias'
        try: alias.symlink_to(self.store,target_is_directory=True)
        except OSError: self.skipTest('Symlink privilege unavailable')
        self.cfg['external_root']=str(alias); self.save()
        with self.assertRaises(b.BackupError): self.run_external()
    def test_streaming_reads_are_bounded(self):
        path,cfg,manifest,seal=self.make_package()
        real=b.reader
        @contextlib.contextmanager
        def bounded(path):
            with real(path) as incoming:
                class Reader:
                    def read(self,size=-1):
                        self_outer.assertGreater(size,0)
                        self_outer.assertLessEqual(size,16*e.CHUNK)
                        return incoming.read(size)
                    def __getattr__(self,name): return getattr(incoming,name)
                yield Reader()
        self_outer=self
        with patch.object(b,'reader',bounded):
            self.assertTrue(e.verify_package(path,cfg,manifest['backup_id'],'db',seal)['package_verified'])
    def test_foreign_plain_inode_never_removed(self):
        cfg=e.load_config(self.config); run,_=e.make_run(cfg); registry=e.OwnedOutputs(run,cfg)
        plain=run/'plain.tar'
        with registry.active(),e.owned_output(plain) as stream: stream.write(b'owned')
        foreign=run/'foreign'; foreign.write_bytes(b'foreign')
        os.replace(foreign,plain)
        with self.assertRaisesRegex(b.BackupError,'OWNERSHIP_LOST'): registry.cleanup(plain)
        self.assertEqual(plain.read_bytes(),b'foreign')
    def test_final_publication_is_exclusive(self):
        original=e.copy_cipher
        def compete(source,target,expected,probe,cfg,**kwargs):
            if target.name.endswith('-db.age') and not target.name.startswith('.'):
                target.write_bytes(b'foreign-publisher')
            return original(source,target,expected,probe,cfg,**kwargs)
        with patch.object(e,'copy_cipher',side_effect=compete),self.assertRaises(Exception): self.run_external()
        final=list(self.store.glob('*-db.age'))[0]
        self.assertEqual(final.read_bytes(),b'foreign-publisher')
        self.assertFalse(self.receipts())

    def test_age_subprocess_contract_has_no_secret_environment_or_overwrite_flag(self):
        cfg=e.load_config(self.config)
        age=e.Age(cfg)
        source=self.root/'input-package'; source.write_bytes(b'package')
        destination=self.root/'cipher-result'
        def command(args,**kwargs):
            self.assertEqual(args[1:],['--encrypt','--recipients-file',str(self.recipient)])
            self.assertNotIn('F19_SYNTHETIC_SECRET',kwargs['env'])
            self.assertIsNotNone(kwargs['input_file'])
            kwargs['output_file'].write(b'age-encryption.org/v1\nmock-contract-only')
        with patch.object(age,'ready',return_value=self.keys/'candidate-age'), \
             patch.dict(os.environ,{'F19_SYNTHETIC_SECRET':'do-not-propagate'}), \
             patch.object(e.pg,'command',side_effect=command):
            age.encrypt(source,destination,timeout=3)
        self.assertTrue(destination.is_file())
    def test_large_payload_streaming_package(self):
        # Synthetic standalone package; no application source or actual backup.
        path,cfg,manifest,seal=self.make_package()
        with tarfile.open(path,'r:') as archive:
            rows=[(copy.copy(m),archive.extractfile(m).read()) for m in archive]
        payload=b'x'*(5*e.CHUNK+17)
        original=json.loads(rows[1][1]); original['database']['size']=len(payload)
        original['database']['sha256']=hashlib.sha256(payload).hexdigest()
        raw=json.dumps(original).encode(); seal=hashlib.sha256(raw).hexdigest()
        publication={'format':'f19-publication-v1','backup_id':manifest['backup_id'],'manifest_sha256':seal}
        pub=json.dumps(publication).encode()
        info=json.loads(rows[0][1]); info['files']=e.selected_files(original,'db')
        info['source_manifest_sha256']=seal; info['source_publication_sha256']=hashlib.sha256(pub).hexdigest()
        values={'package-manifest.json':json.dumps(info).encode(),'source-manifest.json':raw,
                'source-publication.json':pub,'database.dump':payload}
        self.rewrite_tar(path,lambda items:[(m,values.get(m.name,d)) for m,d in items])
        self.assertTrue(e.verify_package(path,cfg,manifest['backup_id'],'db',seal)['package_verified'])
    def test_store_root_replacement_detected(self):
        cfg=e.load_config(self.config); probe=e.StoreProbe(cfg,self.storage); probe.check()
        self.store.rename(self.root/'old-store'); self.store.mkdir(mode=0o700)
        b.write_json(self.store/'.f19-store.json',{'format':'f19-store-v1','store_id':'d'*64})
        with self.assertRaisesRegex(b.BackupError,'PATH_CHANGED'): probe.check()
    def test_lock_replacement_detected(self):
        if os.name=='nt': self.skipTest('Windows keeps the active lock file non-deletable')
        def hook():
            (self.scratch/'.f19.lock').unlink()
            (self.scratch/'.f19.lock').write_bytes(b'foreign')
        self.crypto.hook=hook
        with self.assertRaises(b.BackupError): self.run_external()
        self.assert_no_plain()
    def test_decrypt_session_change_rejected(self):
        self.run_external(); start=self.storage.calls
        def hook(store):
            if store.calls>start+2: store.session='f'*64
        self.storage.hook=hook
        with self.assertRaisesRegex(b.BackupError,'STORE_SESSION_CHANGED'):
            e.decrypt_verify(self.receipts()[0],self.config,self.identity,storage=self.storage,crypto=self.crypto)
        self.assert_no_plain()
    def test_plain_write_failure_cleanup(self):
        original=e.package
        def broken(bundle,manifest,seal,kind,destination,cfg):
            with e.owned_output(destination) as out: out.write(b'partial plaintext')
            b.fail('MOCK_PACKAGE_FAILED')
        with patch.object(e,'package',side_effect=broken),self.assertRaises(b.BackupError): self.run_external()
        self.assert_no_plain(); self.assertFalse(self.receipts())
    def test_receipt_missing_file_fails_closed(self):
        self.run_external(); receipt=self.receipts()[0]
        (self.store/b.read_json(receipt)['ciphertext']['filename']).unlink()
        with self.assertRaises(Exception): e.verify_external(receipt,self.config,storage=self.storage)
    def test_receipt_integer_status_cannot_masquerade_as_bool(self):
        self.run_external(); receipt=self.receipts()[0]; value=b.read_json(receipt)
        value['status']['external_copy_verified']=1
        receipt.write_text(json.dumps(value),encoding='utf-8')
        with self.assertRaises(b.BackupError): e.verify_external(receipt,self.config,storage=self.storage)
    def test_empty_encryption_output_rejected(self):
        def empty(source,destination,*,timeout):
            with e.owned_output(destination): pass
        with patch.object(self.crypto,'encrypt',side_effect=empty),self.assertRaisesRegex(b.BackupError,'EMPTY_ENCRYPTED'):
            self.run_external()
        self.assert_no_plain(); self.assertFalse(self.receipts())
    def test_malformed_package_json_rejected(self):
        def mutate(rows): return [(m,b'[]' if m.name=='package-manifest.json' else data) for m,data in rows]
        self.assert_package_rejected(mutate)


    def test_simultaneous_operational_age_tag_spoof_is_blocked_without_outputs(self):
        self.storage.mode='operational'; self.crypto.mode='age'
        before=self.snapshot(self.store)
        with self.assertRaisesRegex(b.BackupError,'STORAGE_ADAPTER_UNAVAILABLE'):
            self.run_external()
        self.assertEqual(self.crypto.calls,0)
        self.assertEqual(self.snapshot(self.store),before)
        self.assertEqual(list(self.scratch.iterdir()),[])
    def test_age_tag_cannot_promote_synthetic_crypto(self):
        self.crypto.mode='age'
        with self.assertRaisesRegex(b.BackupError,'SYNTHETIC_CRYPTO_REQUIRED'): self.run_external()
        self.assertEqual(self.crypto.calls,0); self.assertFalse(self.receipts())
    def test_decrypt_tag_spoof_cannot_return_crypto_success(self):
        self.run_external(); receipt=self.receipts()[0]
        self.crypto.mode='age'
        with self.assertRaisesRegex(b.BackupError,'SYNTHETIC_CRYPTO_REQUIRED'):
            e.decrypt_verify(receipt,self.config,self.identity,storage=self.storage,crypto=self.crypto)
        self.storage.mode='operational'
        with self.assertRaisesRegex(b.BackupError,'STORAGE_ADAPTER_UNAVAILABLE'):
            e.decrypt_verify(receipt,self.config,self.identity,storage=self.storage,crypto=self.crypto)
    def test_all_public_store_entrypoints_reject_operational(self):
        self.storage.mode='operational'
        for invoke in [lambda:e.verify_external(self.config,self.config,storage=self.storage),
                       lambda:e.external_restore_plan([],self.config,storage=self.storage)]:
            with self.assertRaisesRegex(b.BackupError,'STORAGE_ADAPTER_UNAVAILABLE'): invoke()
    def test_synthetic_evidence_never_claims_actual_crypto(self):
        result=self.run_external()
        self.assertIs(result['cryptographic_verification'],False)
        for package in result['packages'].values():
            self.assertEqual(package['receipt']['mode'],'synthetic')
            self.assertEqual(package['receipt']['crypto'],'mock')
        decoded=e.decrypt_verify(self.receipts()[0],self.config,self.identity,storage=self.storage,crypto=self.crypto)
        self.assertIs(decoded['cryptographic_verification'],False)
    def test_mid_execution_crypto_tag_change_fails_without_receipt(self):
        self.crypto.hook=lambda:setattr(self.crypto,'mode','age')
        with self.assertRaisesRegex(b.BackupError,'SYNTHETIC_CRYPTO_REQUIRED'): self.run_external()
        self.assertFalse(self.receipts()); self.assert_no_plain()
    def test_no_automatic_real_age_from_public_entrypoint(self):
        with patch.object(e.Age,'ready',side_effect=AssertionError('No real tool launch')):
            with self.assertRaisesRegex(b.BackupError,'SYNTHETIC_CRYPTO_REQUIRED'):
                e.externalize(self.bundle,self.config,storage=self.storage)

    def test_extensions_rejected_before_payload_processing(self):
        cfg=e.load_config(self.config)
        for kind in [tarfile.XHDTYPE,tarfile.XGLTYPE,tarfile.GNUTYPE_LONGNAME,tarfile.GNUTYPE_LONGLINK,tarfile.GNUTYPE_SPARSE]:
            for compressed in (False,True):
                with self.subTest(kind=kind,compressed=compressed):
                    info=tarfile.TarInfo('extension'); info.type=kind; info.size=1024**3
                    data=info.tobuf(format=tarfile.USTAR_FORMAT)+bytes(10240)
                    path=self.root/'untrusted.tar'; path.write_bytes(gzip.compress(data) if compressed else data)
                    real=b.reader; read_sizes=[]; read_total=[]
                    @contextlib.contextmanager
                    def tracked(target):
                        with real(target) as stream:
                            class Track:
                                def read(self,size=-1):
                                    read_sizes.append(size)
                                    block=stream.read(size); read_total.append(len(block)); return block
                                def __getattr__(self,name): return getattr(stream,name)
                            yield Track()
                    with patch.object(b,'reader',tracked), \
                         patch.object(tarfile.TarInfo,'_proc_pax',side_effect=AssertionError('PAX payload consumed')) as pax, \
                         patch.object(tarfile.TarInfo,'_proc_gnulong',side_effect=AssertionError('GNU payload consumed')) as long, \
                         patch.object(tarfile.TarInfo,'_proc_sparse',side_effect=AssertionError('Sparse payload consumed')) as sparse:
                        with self.assertRaisesRegex(b.BackupError,'UNSUPPORTED_TAR'):
                            e.verify_package(path,cfg,self.bundle.name,'db','e'*64)
                        pax.assert_not_called(); long.assert_not_called(); sparse.assert_not_called()
                    self.assertTrue(all(0<=size<=10240 for size in read_sizes))
                    self.assertLessEqual(sum(read_total),10242)
    def test_large_regular_header_rejected_before_declared_payload_read(self):
        cfg=e.load_config(self.config); info=tarfile.TarInfo('database.dump'); info.size=1024**3
        path=self.root/'header.tar'; path.write_bytes(info.tobuf(format=tarfile.USTAR_FORMAT))
        with self.assertRaisesRegex(b.BackupError,'ARCHIVE_LIMIT_EXCEEDED'):
            e.verify_package(path,cfg,self.bundle.name,'db','e'*64)
    def test_metadata_header_limit_precedes_payload_read(self):
        cfg=e.load_config(self.config); info=tarfile.TarInfo('source-manifest.json'); info.size=17*e.CHUNK
        path=self.root/'metadata.tar'; path.write_bytes(info.tobuf(format=tarfile.USTAR_FORMAT))
        with self.assertRaisesRegex(b.BackupError,'ARCHIVE_METADATA_TOO_LARGE'):
            e.verify_package(path,cfg,self.bundle.name,'db','e'*64)
    def test_decoded_byte_budget_applies_to_tar_and_gzip_trailing_data(self):
        for compressed in (False,True):
            with self.subTest(compressed=compressed):
                path,cfg,manifest,seal=self.make_package(); data=path.read_bytes()+bytes(65536)
                path.write_bytes(gzip.compress(data) if compressed else data)
                cfg['max_package_bytes']=32*1024; cfg['max_files']=10
                real=e.LimitedReader; observed=[]
                def factory(stream,limit,code):
                    reader=real(stream,limit,code); observed.append(reader); return reader
                with patch.object(e,'LimitedReader',side_effect=factory):
                    with self.assertRaisesRegex(b.BackupError,'ARCHIVE_DECODED_LIMIT_EXCEEDED'):
                        e.verify_package(path,cfg,manifest['backup_id'],'db',seal)
                decoded=[r for r in observed if r.code=='ARCHIVE_DECODED_LIMIT_EXCEEDED'][0]
                self.assertLessEqual(decoded.count,decoded.limit+1)
    def test_limited_reader_caps_request_before_reading(self):
        requests=[]
        class Input:
            def read(self,size): requests.append(size); return b'x'*size
        reader=e.LimitedReader(Input(),10,'BOUND_EXCEEDED')
        with self.assertRaisesRegex(b.BackupError,'BOUND_EXCEEDED'): reader.read(10000)
        self.assertEqual(requests,[11]); self.assertEqual(reader.count,11)
    def test_gzip_crc_is_checked_even_after_tar_end(self):
        self.cfg['compression']='gzip'; self.save()
        path,cfg,manifest,seal=self.make_package()
        data=bytearray(path.read_bytes()); data[-8]^=1; path.write_bytes(data)
        with self.assertRaisesRegex(b.BackupError,'INVALID_PACKAGE_ARCHIVE'):
            e.verify_package(path,cfg,manifest['backup_id'],'db',seal)

    def test_encrypt_and_cleanup_failures_preserve_both_diagnostics(self):
        self.crypto.fail_at=1; stderr=io.StringIO()
        with patch.object(e,'remove_owned_plain',side_effect=OSError('sensitive raw error')), \
             contextlib.redirect_stderr(stderr):
            with self.assertRaisesRegex(b.BackupError,'MOCK_ENCRYPTION_FAILED') as caught: self.run_external()
        diagnostic=caught.exception.f19_cleanup
        self.assertEqual(diagnostic['primary_error'],'MOCK_ENCRYPTION_FAILED')
        self.assertEqual(diagnostic['cleanup_error'],'PLAIN_CLEANUP_FAILED')
        self.assertTrue(diagnostic['plaintext_remaining_possible'])
        self.assertEqual(self.run_state()['cleanup'],diagnostic)
        self.assertTrue(list(self.scratch.rglob('db.tar')))
        self.assertFalse(self.receipts())
        self.assertNotIn('sensitive raw error',stderr.getvalue()); self.assertNotIn(str(self.root),stderr.getvalue())
    def test_decrypt_and_cleanup_failures_preserve_primary_and_residue(self):
        self.run_external(); self.crypto.bad_key=True; stderr=io.StringIO()
        with patch.object(e,'remove_owned_plain',side_effect=OSError('private error')),contextlib.redirect_stderr(stderr):
            with self.assertRaisesRegex(b.BackupError,'MOCK_WRONG_IDENTITY') as caught:
                e.decrypt_verify(self.receipts()[0],self.config,self.identity,storage=self.storage,crypto=self.crypto)
        self.assertEqual(caught.exception.f19_cleanup['primary_error'],'MOCK_WRONG_IDENTITY')
        diagnostics=[b.read_json(p) for p in self.scratch.rglob('cleanup.json')]
        self.assertTrue(any(d['plaintext_remaining_possible'] and d['primary_error']=='MOCK_WRONG_IDENTITY' for d in diagnostics))
        self.assertTrue(list(self.scratch.rglob('decrypted.tar')))
        self.assertNotIn('private error',stderr.getvalue())
    def test_cleanup_failure_without_primary_is_never_success(self):
        with patch.object(e,'remove_owned_plain',side_effect=OSError('private')),contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaisesRegex(b.BackupError,'PLAIN_CLEANUP_FAILED') as caught: self.run_external()
        self.assertIsNone(caught.exception.f19_cleanup['primary_error']); self.assertFalse(self.receipts())
    def test_cleanup_diagnostic_survives_journal_failure(self):
        self.crypto.fail_at=1; stderr=io.StringIO(); write=b.replace_owned_json
        def broken(stage,name,value):
            if self.crypto.calls: raise OSError('private journal error')
            return write(stage,name,value)
        with patch.object(b,'replace_owned_json',side_effect=broken), \
             patch.object(e,'remove_owned_plain',side_effect=OSError('private cleanup error')),contextlib.redirect_stderr(stderr):
            with self.assertRaisesRegex(b.BackupError,'MOCK_ENCRYPTION_FAILED') as caught: self.run_external()
        self.assertTrue(caught.exception.f19_cleanup['plaintext_remaining_possible'])
        output=json.loads(stderr.getvalue())
        self.assertEqual(output['cleanup']['primary_error'],'MOCK_ENCRYPTION_FAILED')
        self.assertNotIn('private',stderr.getvalue()); self.assertNotIn(str(self.root),stderr.getvalue())
    def test_cleanup_ownership_loss_is_recorded_without_forced_deletion(self):
        self.crypto.fail_at=1
        with patch.object(e,'remove_owned_plain',side_effect=b.BackupError('PLAIN_TEMP_OWNERSHIP_LOST')), \
             contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(b.BackupError) as caught: self.run_external()
        self.assertEqual(caught.exception.f19_cleanup['cleanup_error'],'PLAIN_TEMP_OWNERSHIP_LOST')
        self.assertTrue(list(self.scratch.rglob('db.tar')))

    def test_copy_returns_identity_from_created_handle(self):
        cfg=e.load_config(self.config); source=self.root/'cipher-input'; source.write_bytes(b'test')
        target=self.store/'test.part'; probe=e.StoreProbe(cfg,self.storage)
        identity=e.copy_cipher(source,target,b.file_info(source),probe,cfg)
        self.assertEqual(identity,e.pg.identity(target.stat()))
    def test_part_replacement_blocks_final_publication_and_foreign_deletion(self):
        real=e.copy_cipher; foreign=[]
        def replace(source,target,expected,probe,cfg,**kwargs):
            identity=real(source,target,expected,probe,cfg,**kwargs)
            if target.suffix=='.part':
                target.rename(target.with_suffix('.owned'))
                target.write_bytes(b'foreign part'); foreign.append(target)
            return identity
        with patch.object(e,'copy_cipher',side_effect=replace),self.assertRaisesRegex(b.BackupError,'OWNERSHIP_LOST'):
            self.run_external()
        self.assertEqual(foreign[0].read_bytes(),b'foreign part')
        self.assertFalse(self.receipts()); self.assertFalse(list(self.store.glob('*-db.age')))
    def test_part_replacement_at_cleanup_is_not_deleted_or_committed(self):
        real=e.remove_owned_plain; foreign=[]
        def replace(path,identity):
            if path.suffix=='.part':
                path.rename(path.with_suffix('.owned')); path.write_bytes(b'foreign'); foreign.append(path)
            return real(path,identity)
        with patch.object(e,'remove_owned_plain',side_effect=replace),self.assertRaisesRegex(b.BackupError,'OWNERSHIP_LOST'):
            self.run_external()
        self.assertEqual(foreign[0].read_bytes(),b'foreign')
        self.assertFalse(self.receipts()); self.assertTrue(list(self.store.glob('*.pending.json')))
    def test_replaced_source_identity_rejected_before_copy(self):
        cfg=e.load_config(self.config); source=self.root/'source.age'; source.write_bytes(b'owned')
        identity=e.pg.identity(source.stat()); source.rename(self.root/'original.age'); source.write_bytes(b'foreign')
        with self.assertRaisesRegex(b.BackupError,'OWNERSHIP_LOST'):
            e.copy_cipher(source,self.store/'next.part',b.file_info(source),e.StoreProbe(cfg,self.storage),cfg,source_identity=identity)
        self.assertEqual(source.read_bytes(),b'foreign')

    def test_readonly_verification_timeout_during_hashing(self):
        self.run_external(); real=b.file_info; clock=[0]
        def advancing(path):
            if path.suffix=='.age': clock[0]=31
            return real(path)
        with patch.object(e.time,'monotonic',side_effect=lambda:clock[0]),patch.object(b,'file_info',side_effect=advancing):
            with self.assertRaisesRegex(b.BackupError,'EXTERNAL_TIMEOUT'):
                e.verify_external(self.receipts()[0],self.config,storage=self.storage)
    def test_restore_plan_has_one_deadline_for_all_receipts(self):
        self.run_external(); real=e.check_receipt; clock=[0]; calls=[]
        def advancing(*args):
            value=real(*args); calls.append(value); clock[0]=31; return value
        with patch.object(e.time,'monotonic',side_effect=lambda:clock[0]),patch.object(e,'check_receipt',side_effect=advancing):
            with self.assertRaisesRegex(b.BackupError,'EXTERNAL_TIMEOUT'):
                e.external_restore_plan(self.receipts(),self.config,storage=self.storage)
        self.assertEqual(len(calls),1)
    def test_readonly_verification_cancellation_restores_handlers(self):
        self.run_external(); initial=signal.getsignal(signal.SIGINT)
        def cancel(store): signal.raise_signal(signal.SIGINT)
        self.storage.hook=cancel
        with self.assertRaises(b.BackupError): e.verify_external(self.receipts()[0],self.config,storage=self.storage)
        self.assertIs(signal.getsignal(signal.SIGINT),initial)

    def test_partial_copy_records_blocks_before_failure(self):
        cfg=e.load_config(self.config); source=self.root/'blocks.age'; source.write_bytes(b'abcdefgh')
        target=self.store/'partial.part'; probe=e.StoreProbe(cfg,self.storage)
        calls=[]; real_space=b.space
        def fail_space(root,needed):
            calls.append(needed)
            if len(calls)==2: b.fail('INSUFFICIENT_DISK')
            return real_space(root,needed)
        with patch.object(e,'CHUNK',4),patch.object(b,'space',side_effect=fail_space):
            with self.assertRaisesRegex(b.BackupError,'INSUFFICIENT_DISK'):
                e.copy_cipher(source,target,b.file_info(source),probe,cfg)
        self.assertEqual(target.read_bytes(),b'abcd'); self.assertEqual(source.read_bytes(),b'abcdefgh')
    def test_multiblock_copy_disconnect_after_first_block(self):
        cfg=e.load_config(self.config); source=self.root/'blocks.age'; source.write_bytes(b'abcdefghijkl')
        target=self.store/'partial.part'; probe=e.StoreProbe(cfg,self.storage)
        def disconnect(store):
            if store.calls>=3: store.connected=False
        self.storage.hook=disconnect
        with patch.object(e,'CHUNK',4),self.assertRaisesRegex(b.BackupError,'STORE_CONNECTION'):
            e.copy_cipher(source,target,b.file_info(source),probe,cfg)
        self.assertEqual(target.read_bytes(),b'abcd')
    def test_multiblock_copy_session_change_after_first_block(self):
        cfg=e.load_config(self.config); source=self.root/'blocks.age'; source.write_bytes(b'abcdefghijkl')
        target=self.store/'partial.part'; probe=e.StoreProbe(cfg,self.storage)
        def disconnect(store):
            if store.calls>=3: store.session='f'*64
        self.storage.hook=disconnect
        with patch.object(e,'CHUNK',4),self.assertRaisesRegex(b.BackupError,'STORE_SESSION_CHANGED'):
            e.copy_cipher(source,target,b.file_info(source),probe,cfg)
        self.assertEqual(target.read_bytes(),b'abcd')
    def test_multiblock_copy_timeout_and_cancel_preserve_partial_and_original(self):
        cfg=e.load_config(self.config); source=self.root/'blocks.age'; source.write_bytes(b'abcdefghijkl')
        for code in ('EXTERNAL_TIMEOUT','BACKUP_CANCELLED'):
            with self.subTest(code=code):
                target=self.store/(code+'.part'); count=[0]
                def checkpoint():
                    count[0]+=1
                    if target.exists() and target.stat().st_size>=4: b.fail(code)
                # File buffering is flushed on each block only in this synthetic wrapper.
                exclusive=e.pg.exclusive_file
                @contextlib.contextmanager
                def unbuffered(path):
                    with exclusive(path) as stream:
                        class Output:
                            def write(self,data): stream.write(data); stream.flush()
                            def __getattr__(self,name): return getattr(stream,name)
                        yield Output()
                with patch.object(e,'CHUNK',4),patch.object(e.pg,'exclusive_file',unbuffered),e.pg.execution(checkpoint):
                    with self.assertRaisesRegex(b.BackupError,code):
                        e.copy_cipher(source,target,b.file_info(source),e.StoreProbe(cfg,self.storage),cfg)
                self.assertEqual(target.read_bytes(),b'abcd'); self.assertEqual(source.read_bytes(),b'abcdefghijkl')

    def test_decrypt_preflight_hash_uses_same_timeout_before_plain_creation(self):
        self.run_external(); real=b.file_info; clock=[0]
        def advancing(path):
            if path.suffix=='.age': clock[0]=31
            return real(path)
        before=set(self.scratch.iterdir())
        with patch.object(e.time,'monotonic',side_effect=lambda:clock[0]),patch.object(b,'file_info',side_effect=advancing):
            with self.assertRaisesRegex(b.BackupError,'EXTERNAL_TIMEOUT'):
                e.decrypt_verify(self.receipts()[0],self.config,self.identity,storage=self.storage,crypto=self.crypto)
        self.assert_no_plain(); self.assertEqual(set(self.scratch.iterdir()),before)


class SelectionSnapshotTests(unittest.TestCase):
    setUp = ExternalTests.setUp
    tearDown = ExternalTests.tearDown
    snapshot = ExternalTests.snapshot
    save = ExternalTests.save
    run_external = ExternalTests.run_external
    receipts = ExternalTests.receipts
    make_package = ExternalTests.make_package
    assert_no_plain = ExternalTests.assert_no_plain

    @contextlib.contextmanager
    def after_verification(self, action):
        # Old and new implementations share this precise verification boundary.
        name = "_verified_manifest" if hasattr(b, "_verified_manifest") else "verify"
        original = getattr(b, name)
        path = self.bundle / "manifest.json"
        raw = path.read_bytes()
        mode = path.stat().st_mode
        calls = []
        def changed(*args, **kwargs):
            value = original(*args, **kwargs)
            if not calls:
                calls.append(True)
                action(path, raw)
            return value
        try:
            with patch.object(b, name, side_effect=changed):
                yield raw
        finally:
            path.write_bytes(raw)
            path.chmod(mode)
        self.assertTrue(calls)

    def assert_original_selected(self, selected, raw):
        bundle, manifest, digest = selected
        self.assertEqual(bundle, self.bundle)
        self.assertEqual(manifest, json.loads(raw))
        self.assertEqual(digest, hashlib.sha256(raw).hexdigest())

    def test_select_normal_snapshot(self):
        raw = (self.bundle / "manifest.json").read_bytes()
        self.assert_original_selected(e.select(self.bundle), raw)

    def test_select_changed_after_verification_keeps_A(self):
        def change(path, raw):
            replacement = raw.replace(b"f19-bundle-v1", b"f19-bundle-v9", 1)
            self.assertEqual(len(raw), len(replacement))
            self.assertNotEqual(hashlib.sha256(raw).digest(), hashlib.sha256(replacement).digest())
            path.write_bytes(replacement)
        with self.after_verification(change) as raw:
            self.assert_original_selected(e.select(self.bundle), raw)

    def test_select_replaced_after_verification_keeps_A(self):
        def replace(path, raw):
            other = self.root / "replacement-manifest"
            other.write_bytes(raw.replace(b"f19-bundle-v1", b"f19-bundle-v9", 1))
            os.replace(other, path)
        with self.after_verification(replace) as raw:
            self.assert_original_selected(e.select(self.bundle), raw)

    def test_select_deleted_after_verification_keeps_A(self):
        with self.after_verification(lambda path, raw: path.unlink()) as raw:
            self.assert_original_selected(e.select(self.bundle), raw)

    def test_select_mtime_restored_after_verification_keeps_A(self):
        def change(path, raw):
            state = path.stat()
            path.write_bytes(raw.replace(b"f19-bundle-v1", b"f19-bundle-v9", 1))
            os.utime(path, ns=(state.st_atime_ns, state.st_mtime_ns))
        with self.after_verification(change) as raw:
            self.assert_original_selected(e.select(self.bundle), raw)

    def test_select_has_no_post_verification_manifest_read(self):
        original = b.reader
        deny = []
        @contextlib.contextmanager
        def guarded(path):
            if path == self.bundle / "manifest.json" and deny:
                raise PermissionError("synthetic post-verification access failure")
            with original(path) as stream:
                yield stream
        with patch.object(b, "reader", guarded):
            with self.after_verification(lambda path, raw: deny.append(True)) as raw:
                self.assert_original_selected(e.select(self.bundle), raw)

    def test_select_raw_whitespace_and_order_hash(self):
        path = self.bundle / "manifest.json"
        original = path.read_bytes()
        publication = self.bundle / "publication.json"
        original_receipt = publication.read_bytes()
        raw = (" \n" + json.dumps(dict(reversed(list(json.loads(original).items()))), indent=3) + "\n ").encode()
        try:
            path.write_bytes(raw)
            receipt = json.loads(original_receipt)
            receipt["manifest_sha256"] = hashlib.sha256(raw).hexdigest()
            publication.write_text(json.dumps(receipt), encoding="utf-8")
            self.assert_original_selected(e.select(self.bundle), raw)
        finally:
            path.write_bytes(original)
            publication.write_bytes(original_receipt)

    def test_select_returned_object_mutation_is_not_shared(self):
        raw = (self.bundle / "manifest.json").read_bytes()
        first = e.select(self.bundle)
        first[1]["database"]["sha256"] = "0" * 64
        first[1]["documents"].clear()
        self.assert_original_selected(e.select(self.bundle), raw)

    def test_select_db_pdf_and_publication_match(self):
        _, manifest, digest = e.select(self.bundle)
        self.assertEqual(e.selected_files(manifest, "db"), [manifest["database"], manifest["database_metadata"]])
        self.assertEqual(e.selected_files(manifest, "pdf"), manifest["documents"])
        receipt = json.loads((self.bundle / "publication.json").read_bytes())
        self.assertEqual(receipt["manifest_sha256"], digest)

    def test_select_invalid_manifest_rejected(self):
        path = self.bundle / "manifest.json"
        raw = path.read_bytes()
        try:
            path.write_bytes(raw.replace(b"f19-bundle-v1", b"f19-bundle-v9", 1))
            with self.assertRaisesRegex(b.BackupError, "INVALID_MANIFEST"):
                e.select(self.bundle)
        finally:
            path.write_bytes(raw)

    def test_select_db_error_propagates(self):
        path = self.bundle / "database.dump"
        raw = path.read_bytes()
        try:
            path.write_bytes(b"corrupt")
            with self.assertRaisesRegex(b.BackupError, "CHECKSUM_MISMATCH"):
                e.select(self.bundle)
        finally:
            path.write_bytes(raw)

    def test_select_pdf_error_propagates(self):
        path = self.bundle / "documents" / fixtures.NAME
        raw = path.read_bytes()
        try:
            path.write_bytes(b"corrupt")
            with self.assertRaisesRegex(b.BackupError, "CHECKSUM_MISMATCH"):
                e.select(self.bundle)
        finally:
            path.write_bytes(raw)

    def test_select_publication_error_propagates(self):
        path = self.bundle / "publication.json"
        raw = path.read_bytes()
        try:
            receipt = json.loads(raw)
            receipt["manifest_sha256"] = "0" * 64
            path.write_text(json.dumps(receipt), encoding="utf-8")
            with self.assertRaisesRegex(b.BackupError, "PUBLICATION_UNCONFIRMED"):
                e.select(self.bundle)
        finally:
            path.write_bytes(raw)

    def test_select_checkpoint_failure_propagates(self):
        with patch.object(e.pg, "checkpoint", side_effect=b.BackupError("EXTERNAL_TIMEOUT")):
            with self.assertRaisesRegex(b.BackupError, "EXTERNAL_TIMEOUT"):
                e.select(self.bundle)

    def test_changed_path_blocks_package_after_selection(self):
        cfg = e.load_config(self.config)
        with self.after_verification(lambda path, raw: path.write_bytes(raw.replace(b"f19-bundle-v1", b"f19-bundle-v9", 1))) as raw:
            bundle, manifest, digest = e.select(self.bundle)
            self.assert_original_selected((bundle, manifest, digest), raw)
            with self.assertRaises(b.BackupError):
                e.package(bundle, manifest, digest, "db", self.scratch / "changed.tar", cfg)

    def test_wrong_package_seal_rejected(self):
        path, cfg, manifest, digest = self.make_package()
        wrong = "0" * 64 if digest != "0" * 64 else "1" * 64
        with self.assertRaisesRegex(b.BackupError, "PACKAGE_PROVENANCE_MISMATCH"):
            e.verify_package(path, cfg, manifest["backup_id"], "db", wrong)

    def test_changed_snapshot_cannot_enter_crypto_or_copy(self):
        original = e.package
        path = self.bundle / "manifest.json"
        raw = path.read_bytes()
        def changed(*args, **kwargs):
            # Change precisely after the selected A was passed into packaging.
            path.write_bytes(raw.replace(b"f19-bundle-v1", b"f19-bundle-v9", 1))
            return original(*args, **kwargs)
        try:
            with patch.object(e, "package", side_effect=changed), \
                    patch.object(self.crypto, "encrypt", wraps=self.crypto.encrypt) as encrypt, \
                    patch.object(e, "copy_cipher", wraps=e.copy_cipher) as copy_cipher:
                with self.assertRaises(b.BackupError):
                    self.run_external()
                encrypt.assert_not_called()
                copy_cipher.assert_not_called()
                self.assertEqual(self.receipts(), [])
        finally:
            path.write_bytes(raw)
        self.assert_no_plain()

    def test_mutated_selected_object_cannot_pass_package_validation(self):
        path, cfg, manifest, digest = self.make_package()
        manifest["database"]["sha256"] = "0" * 64
        with self.assertRaises(b.BackupError):
            e.package(self.bundle, manifest, digest, "db", self.scratch / "mutated.tar", cfg)


if __name__=='__main__': unittest.main()
