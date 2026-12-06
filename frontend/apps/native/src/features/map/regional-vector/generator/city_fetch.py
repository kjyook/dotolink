"""Credential-free pinned public connection for offline source acquisition."""
import http.client
import ipaddress
import socket
import ssl
import threading
import time

HOST = 'download.geofabrik.de'
PUBLIC_HOSTS = frozenset((HOST,'overturemaps-us-west-2.s3.us-west-2.amazonaws.com'))
_dns_lock = threading.Lock()
_dns_pending = None


def public_ip(value):
    try:
        address = ipaddress.ip_address(value)
    except ValueError as error:
        raise ValueError('source-invalid-address') from error
    if not address.is_global or address.is_multicast or address.is_reserved or address.is_unspecified:
        raise ValueError('source-nonpublic-address')
    # Do not let IPv6 transition notation hide an internal IPv4 destination.
    if address.version == 6:
        for embedded in [address.ipv4_mapped, address.sixtofour, *(address.teredo or ())]:
            if embedded is not None:
                public_ip(str(embedded))
    return address


def validated_addresses(records):
    if not records:
        raise ValueError('source-empty-dns')
    checked = []
    for family, kind, protocol, _, target in records:
        if family not in (socket.AF_INET, socket.AF_INET6) or kind != socket.SOCK_STREAM or target[1] != 443:
            raise ValueError('source-invalid-dns')
        address = public_ip(target[0])
        if family == socket.AF_INET6 and (len(target) != 4 or target[2] or target[3]):
            raise ValueError('source-scoped-address')
        checked.append((family, kind, protocol, target, address))
    return checked


def resolve_public(timeout, resolver=None, host=HOST):
    """Bound caller wait and retain one occupied slot if OS DNS is still late."""
    global _dns_pending
    if host not in PUBLIC_HOSTS:raise ValueError("source-host-forbidden")
    resolver = resolver or socket.getaddrinfo
    with _dns_lock:
        if _dns_pending is not None and not _dns_pending['done'].is_set():
            raise ValueError('source-dns-pending')
        state = {'done': threading.Event()}
        _dns_pending = state
        def run():
            try:
                state['records'] = resolver(host, 443, type=socket.SOCK_STREAM)
            except Exception as error:
                state['error'] = error
            finally:
                state['done'].set()
        threading.Thread(target=run, daemon=True).start()
    if not state['done'].wait(max(0, timeout)):
        # The native resolver cannot be cancelled: do not retry or add workers.
        raise ValueError('source-dns-unconfirmed')
    if 'error' in state:
        raise state['error']
    return validated_addresses(state['records'])


class PublicConnection(http.client.HTTPSConnection):
    """Connect to the validated address; TLS still verifies the original host."""
    def __init__(self, context, deadline, resolver=None, socket_factory=None, *, host=HOST):
        if host not in PUBLIC_HOSTS:raise ValueError('source-host-forbidden')
        if not context.check_hostname or context.verify_mode != ssl.CERT_REQUIRED:
            raise ValueError('source-tls-verification-required')
        super().__init__(host, timeout=15, context=context)
        self.deadline = deadline
        self.resolver = resolver
        self.socket_factory = socket_factory or socket.socket
        self.transport = None

    def connect(self):
        if self._tunnel_host:
            raise ValueError('source-proxy-forbidden')
        limit = min(self.deadline, time.monotonic() + 15)
        addresses = resolve_public(limit - time.monotonic(), self.resolver, self.host)
        family, kind, protocol, target, expected = addresses[0]
        raw = self.socket_factory(family, kind, protocol)
        try:
            remaining = limit - time.monotonic()
            if remaining <= 0:
                raise TimeoutError('source-connect-timeout')
            raw.settimeout(remaining)
            raw.connect(target)
            if public_ip(raw.getpeername()[0]) != expected:
                raise ValueError('source-peer-mismatch')
            remaining = limit - time.monotonic()
            if remaining <= 0:
                raise TimeoutError('source-connect-timeout')
            raw.settimeout(remaining)
            self.sock = self._context.wrap_socket(raw, server_hostname=self.host)
            if public_ip(self.sock.getpeername()[0]) != expected:
                raise ValueError('source-peer-mismatch')
            self.transport = self.sock
        except BaseException:
            raw.close()
            if self.sock is not None:
                self.sock.close()
                self.sock = None
            raise

    def set_read_timeout(self):
        remaining = self.deadline - time.monotonic()
        if remaining <= 0:
            raise ValueError('source-total-timeout')
        if self.transport is not None:
            self.transport.settimeout(min(60, remaining))
