import hashlib
import json
from pathlib import Path
import socket
import ssl
import tempfile
import threading
import time
import unittest
from unittest.mock import Mock, patch

import city_fetch
import city_sources
from city_fetch import PublicConnection, public_ip, resolve_public, validated_addresses


def answer(ip='93.184.216.34'):
    family = socket.AF_INET6 if ':' in ip else socket.AF_INET
    return [(family, socket.SOCK_STREAM, socket.IPPROTO_TCP, '',
             (ip, 443, 0, 0) if family == socket.AF_INET6 else (ip, 443))]


class Transport:
    def __init__(self, peer='93.184.216.34'):
        self.peer = peer
        self.target = None
        self.closed = False
        self.timeouts = []
    def connect(self, target): self.target = target
    def getpeername(self): return self.peer, 443
    def close(self): self.closed = True
    def settimeout(self, timeout): self.timeouts.append(timeout)


class PublicFetchTests(unittest.TestCase):
    def context(self):
        context = Mock(check_hostname=True, verify_mode=ssl.CERT_REQUIRED)
        context.wrap_socket.side_effect = lambda raw, **kwargs: raw
        return context

    def test_nonpublic_literals_and_mixed_dns_fail_before_connect(self):
        for ip in ['127.0.0.1','10.1.2.3','172.16.2.3','192.168.0.3','169.254.169.254',
                   '100.100.100.200','0.0.0.0','224.0.0.1','240.0.0.1','::1','fc00::1',
                   'fe80::1','ff02::1','::','::ffff:127.0.0.1','2002:7f00:1::']:
            with self.subTest(ip=ip), self.assertRaises(ValueError): public_ip(ip)
            factory = Mock()
            connection = PublicConnection(self.context(),time.monotonic()+15,
                resolver=lambda *args, **kwargs: answer()+answer(ip),socket_factory=factory)
            with self.assertRaises(ValueError): connection.connect()
            factory.assert_not_called()

    def test_validated_ip_is_connected_and_tls_uses_host_without_second_dns(self):
        resolver = Mock(return_value=answer())
        raw = Transport()
        context = self.context()
        connection = PublicConnection(context,time.monotonic()+15,resolver,lambda *args:raw)
        connection.connect()
        self.assertEqual(raw.target,('93.184.216.34',443))
        resolver.assert_called_once_with(city_fetch.HOST,443,type=socket.SOCK_STREAM)
        context.wrap_socket.assert_called_once_with(raw,server_hostname=city_fetch.HOST)
        self.assertTrue(all(0 < v <= 15 for v in raw.timeouts))
        connection.close()

    def test_approved_overture_host_keeps_same_dns_tls_and_closed_allowlist(self):
        host='overturemaps-us-west-2.s3.us-west-2.amazonaws.com'
        resolver=Mock(return_value=answer());raw=Transport();context=self.context()
        connection=PublicConnection(context,time.monotonic()+15,resolver,lambda *a:raw,host=host)
        connection.connect();connection.close()
        resolver.assert_called_once_with(host,443,type=socket.SOCK_STREAM)
        context.wrap_socket.assert_called_once_with(raw,server_hostname=host)
        with self.assertRaisesRegex(ValueError,'host-forbidden'):
            PublicConnection(context,time.monotonic()+15,host='unapproved.example')

    def test_each_reconnection_revalidates_dns_and_rejects_rebinding(self):
        resolver = Mock(side_effect=[answer(),answer('169.254.169.254')])
        factory = Mock(return_value=Transport())
        first = PublicConnection(self.context(),time.monotonic()+15,resolver,factory)
        first.connect();first.close()
        second = PublicConnection(self.context(),time.monotonic()+15,resolver,factory)
        with self.assertRaisesRegex(ValueError,'nonpublic'): second.connect()
        self.assertEqual(resolver.call_count,2)
        self.assertEqual(factory.call_count,1)

    def test_peer_mismatch_or_unverified_tls_is_rejected(self):
        raw = Transport('1.1.1.1');context=self.context()
        connection=PublicConnection(context,time.monotonic()+15,lambda *a,**k:answer(),lambda *a:raw)
        with self.assertRaisesRegex(ValueError,'peer-mismatch'): connection.connect()
        self.assertTrue(raw.closed);context.wrap_socket.assert_not_called()
        for context in [Mock(check_hostname=False,verify_mode=ssl.CERT_REQUIRED),
                        Mock(check_hostname=True,verify_mode=ssl.CERT_NONE)]:
            with self.assertRaisesRegex(ValueError,'tls-verification'): PublicConnection(context,time.monotonic()+15)

    def test_late_dns_keeps_one_slot_until_native_resolver_settles(self):
        release=threading.Event();calls=[]
        def late(*args,**kwargs):
            calls.append(1);release.wait(2);return answer()
        try:
            with self.assertRaisesRegex(ValueError,'dns-unconfirmed'):resolve_public(.01,late)
            with self.assertRaisesRegex(ValueError,'dns-pending'):resolve_public(.01,late)
            self.assertEqual(len(calls),1)
        finally:
            release.set()
            self.assertTrue(city_fetch._dns_pending['done'].wait(2))
        self.assertEqual(len(resolve_public(1,lambda *a,**k:answer())),1)

    def test_empty_scoped_or_wrong_port_dns_is_rejected(self):
        for records in [[],[(socket.AF_INET,socket.SOCK_STREAM,6,'',('93.184.216.34',80))],
                        [(socket.AF_INET6,socket.SOCK_STREAM,6,'',('2606:4700:4700::1111',443,0,2))]]:
            with self.assertRaises(ValueError):validated_addresses(records)

    def test_total_timeout_blocks_next_read(self):
        connection=PublicConnection(self.context(),time.monotonic()-1)
        with self.assertRaisesRegex(ValueError,'total-timeout'):connection.set_read_timeout()


class ArchivedSourceTests(unittest.TestCase):
    def test_resume_uses_pinned_bytes_not_a_self_attested_receipt(self):
        raw=b'public fixed source fixture';digest=hashlib.sha256(raw).hexdigest()
        with tempfile.TemporaryDirectory() as directory, patch.object(city_sources,'SOURCE_BYTES',len(raw)), \
             patch.object(city_sources,'SOURCE_SHA256',digest),patch.object(city_sources,'PublicConnection') as network:
            root=Path(directory);source=root/city_sources.SOURCE_NAME
            record=root/(city_sources.SOURCE_NAME+'.json')
            source.write_bytes(raw)
            saved={'url':city_sources.SOURCE_URL,'sha256':digest,'bytes':len(raw)}
            record.write_text(json.dumps(saved))
            self.assertEqual(city_sources.acquire(root),saved)
            network.assert_not_called()
            altered=b'x'*len(raw);source.write_bytes(altered)
            record.write_text(json.dumps({**saved,'sha256':hashlib.sha256(altered).hexdigest()}))
            with self.assertRaisesRegex(ValueError,'checkpoint-mismatch'):city_sources.acquire(root)
            network.assert_not_called()

    def test_archive_symlink_is_not_an_owned_source(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);target=root/'other';target.write_bytes(b'example')
            (root/city_sources.SOURCE_NAME).symlink_to(target)
            with self.assertRaisesRegex(ValueError,'symlink'):city_sources.acquire(root)

    def test_concurrent_acquisition_cannot_remove_the_active_download(self):
        raw=b'fixed public source';digest=hashlib.sha256(raw).hexdigest()
        entered=threading.Event();release=threading.Event();results=[];failures=[]
        response=Mock(status=200)
        response.getheader.side_effect=lambda name, default=None: str(len(raw)) if name=='Content-Length' else default
        chunks=iter([raw,b''])
        def read(size):
            entered.set()
            if not release.wait(5):raise TimeoutError('test did not release the transfer')
            return next(chunks)
        response.read1.side_effect=read
        connection=Mock();connection.getresponse.return_value=response
        with tempfile.TemporaryDirectory() as directory, patch.object(city_sources,'SOURCE_BYTES',len(raw)), \
             patch.object(city_sources,'SOURCE_SHA256',digest),patch.object(city_sources,'PublicConnection',return_value=connection) as network, \
             patch.object(city_sources.shutil,'disk_usage',return_value=Mock(free=city_sources.RESERVE+city_sources.MAX_FILE)):
            root=Path(directory)
            def acquire():
                try:results.append(city_sources.acquire(root))
                except BaseException as error:failures.append(error)
            first=threading.Thread(target=acquire);first.start()
            try:
                self.assertTrue(entered.wait(5),failures)
                with self.assertRaisesRegex(ValueError,'acquisition-busy'):city_sources.acquire(root)
                self.assertTrue((root/(city_sources.SOURCE_NAME+'.partial')).exists())
            finally:
                release.set();first.join(5)
            self.assertFalse(first.is_alive());self.assertEqual(failures,[])
            self.assertEqual((root/city_sources.SOURCE_NAME).read_bytes(),raw)
            self.assertEqual(results[0]['sha256'],digest)
            network.assert_called_once()
            self.assertEqual(city_sources.acquire(root),results[0])
            network.assert_called_once()

    def test_exclusive_create_failure_preserves_an_unowned_partial(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(city_sources,'SOURCE_BYTES',4), \
             patch.object(city_sources,'PublicConnection') as network, \
             patch.object(city_sources.shutil,'disk_usage',return_value=Mock(free=city_sources.RESERVE+city_sources.MAX_FILE)):
            root=Path(directory);partial=root/(city_sources.SOURCE_NAME+'.partial')
            connection=network.return_value
            connection.request.side_effect=lambda *a,**k:partial.write_bytes(b'foreign owner')
            response=connection.getresponse.return_value;response.status=200
            response.getheader.side_effect=lambda name,default=None:'4' if name=='Content-Length' else default
            with self.assertRaises(FileExistsError):city_sources.acquire(root)
            self.assertEqual(partial.read_bytes(),b'foreign owner')


if __name__=='__main__':unittest.main()
